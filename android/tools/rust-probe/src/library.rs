//! 按曲名和歌手构建排序索引。每条输入为四字节小端长度及完整的 FLAC 元数据。
//! 输出为 UTF-8 的 `曲名\t歌手\n`。同名同歌手的索引键只写一次。

type Key<'a> = (&'a str, &'a str);

const MAX_BLOCKS: usize = 128;
const MAX_COMMENT_BYTES: usize = 8 * 1024 * 1024;
const MAX_COMMENTS: usize = 10_000;
const WHITESPACE: [char; 4] = [' ', '\t', '\r', '\n'];

fn take<'a>(bytes: &mut &'a [u8], length: usize) -> Option<&'a [u8]> {
    let (part, remaining) = bytes.split_at_checked(length)?;
    *bytes = remaining;
    Some(part)
}

fn little_endian_length(bytes: &mut &[u8]) -> Option<usize> {
    let size: [u8; 4] = take(bytes, 4)?.try_into().ok()?;
    usize::try_from(u32::from_le_bytes(size)).ok()
}

fn length_prefixed<'a>(bytes: &mut &'a [u8]) -> Option<&'a [u8]> {
    let length = little_endian_length(bytes)?;
    take(bytes, length)
}

fn comment_key(mut bytes: &[u8]) -> Option<Key<'_>> {
    length_prefixed(&mut bytes)?; // Vendor
    let count = little_endian_length(&mut bytes)?;
    if count > MAX_COMMENTS || count > bytes.len() / 4 {
        return None;
    }
    let mut title = "";
    let mut artist = "";
    for _ in 0..count {
        let entry = length_prefixed(&mut bytes)?;
        let Some(separator) = entry.iter().position(|&byte| byte == b'=') else {
            continue;
        };
        let name = entry[..separator].trim_ascii();
        let field = if title.is_empty() && name.eq_ignore_ascii_case(b"TITLE") {
            &mut title
        } else if artist.is_empty() && name.eq_ignore_ascii_case(b"ARTIST") {
            &mut artist
        } else {
            continue;
        };
        if let Ok(value) = std::str::from_utf8(&entry[separator + 1..]) {
            let value = value.trim_matches(WHITESPACE);
            // 这个实验以制表符与换行分隔索引，字段须能用一行表示。
            if !value.contains(['\t', '\r', '\n']) {
                *field = value;
            }
        }
    }
    (!title.is_empty()).then_some((title, artist))
}

fn flac_key(file: &[u8]) -> Option<Key<'_>> {
    let mut bytes = file.strip_prefix(b"fLaC")?;
    let mut key = None;
    for _ in 0..MAX_BLOCKS {
        let header = take(&mut bytes, 4)?;
        let length = u32::from_be_bytes([0, header[1], header[2], header[3]]) as usize;
        let contents = take(&mut bytes, length)?;
        if key.is_none() && header[0] & 0x7f == 4 && length <= MAX_COMMENT_BYTES {
            key = comment_key(contents);
        }
        if header[0] & 0x80 != 0 {
            return key;
        }
    }
    None
}

/// 返回写入后的字节数。调用者可按输入字节数准备输出区。
pub fn run(mut input: &[u8], output: &mut [u8]) -> usize {
    let mut keys = Vec::new();
    while let Some(file) = length_prefixed(&mut input) {
        if let Some(key) = flac_key(file) {
            keys.push(key);
        }
    }
    keys.sort_unstable();
    keys.dedup();

    let mut used = 0;
    for (title, artist) in keys {
        let title_end = used + title.len();
        let end = title_end + artist.len() + 2;
        if end > output.len() {
            break;
        }
        output[used..title_end].copy_from_slice(title.as_bytes());
        output[title_end] = b'\t';
        output[title_end + 1..end - 1].copy_from_slice(artist.as_bytes());
        output[end - 1] = b'\n';
        used = end;
    }
    used
}

#[cfg(test)]
mod tests {
    use super::*;

    fn frame(bytes: &[u8], target: &mut Vec<u8>) {
        target.extend_from_slice(&(bytes.len() as u32).to_le_bytes());
        target.extend_from_slice(bytes);
    }

    fn comments(entries: &[&[u8]]) -> Vec<u8> {
        let mut result = Vec::new();
        frame(b"Melora", &mut result);
        result.extend_from_slice(&(entries.len() as u32).to_le_bytes());
        for entry in entries {
            frame(entry, &mut result);
        }
        result
    }

    fn flac(comments: &[u8]) -> Vec<u8> {
        let mut file = b"fLaC\x00\x00\x00\x22".to_vec();
        file.extend_from_slice(&[0; 34]);
        file.push(0x84);
        file.extend_from_slice(&(comments.len() as u32).to_be_bytes()[1..]);
        file.extend_from_slice(comments);
        file
    }

    fn append(input: &mut Vec<u8>, entries: &[&[u8]]) {
        frame(&flac(&comments(entries)), input);
    }

    fn index(input: &[u8]) -> String {
        let mut result = vec![0; input.len()];
        let written = run(input, &mut result);
        result.truncate(written);
        String::from_utf8(result).unwrap()
    }

    #[test]
    fn utf8_index_is_sorted_by_title_then_artist_and_contains_unique_keys() {
        let mut input = Vec::new();
        append(&mut input, &["TITLE= 风 ".as_bytes(), b"ARTIST=b"]);
        append(&mut input, &["title=风".as_bytes(), b"artist=a"]);
        append(&mut input, &["TiTlE=风".as_bytes(), b" ARTIST =a"]);
        append(
            &mut input,
            &[b"TITLE=Z", b"ARTIST= ", b"ARTIST=a", b"ARTIST=b"],
        );
        append(&mut input, &[b"TITLE=A"]);
        assert_eq!(index(&input), "A\t\nZ\ta\n风\ta\n风\tb\n");
    }

    #[test]
    fn invalid_metadata_skips_one_file_and_truncated_batch_preserves_previous_keys() {
        let mut input = Vec::new();
        frame(b"wrong magic", &mut input);
        let mut bad_comment = comments(&[b"TITLE=invalid", b"ARTIST=broken"]);
        bad_comment.pop();
        frame(&flac(&bad_comment), &mut input);
        append(&mut input, &[b"ARTIST=No Title"]);
        append(
            &mut input,
            &[b"TITLE=\xff", b"TITLE=good", b"ARTIST=broken\nTSV"],
        );
        input.extend_from_slice(&[17, 0, 0, 0, 1]);
        assert_eq!(index(&input), "good\t\n");
    }

    #[test]
    fn a_short_output_keeps_whole_keys() {
        let mut input = Vec::new();
        append(&mut input, &[b"TITLE=b"]);
        append(&mut input, &[b"TITLE=a"]);
        let mut result = [0; 4];
        let written = run(&input, &mut result);
        assert_eq!(&result[..written], b"a\t\n");
        assert_eq!(result[3], 0);
    }
}
