import assert from 'node:assert/strict'
import test from 'node:test'
import { sdkWithFixture } from './helpers/shipped-sdk.mjs'

const date = '2003-07-31'
const timestamp = 1059580800000
for (const [source, expected, fixture] of [
  ['tx', date, { code: 0, req: { code: 0, data: { meta: { sum: 1 }, body: { song: { list: [
    { title: '曲目', mid: 'track', file: { media_mid: 'media' }, time_public: date, singer: [{ name: '歌手' }] },
  ] } } } } }],
  ['kw', date, { TOTAL: '1', SHOW: '1', abslist: [
    { MUSICRID: 'MUSIC_1', SONGNAME: '曲目', ARTIST: '歌手', RELEASEDATE: date },
  ] }],
  ['kg', date, { data: { total: 1, info: [
    { audio_id: 1, songname: '曲目', singername: '歌手', album_name: '专辑', publish_time: date },
  ] } }],
  ['mg', date, { code: '000000', songResultData: { totalCount: 1, resultList: [[
    { name: '曲目', singerList: [{ name: '歌手' }], songId: '1', copyrightId: 'recording', releaseDate: date },
  ]] } }],
  ['wy', timestamp, { code: 200, result: { songCount: 1, songs: [
    { id: 1, name: '曲目', ar: [{ name: '歌手' }], publishTime: timestamp },
  ] } }],
]) {
  test(source + ' search preserves release metadata for local tag matching', async () => {
    const { data } = await sdkWithFixture({ action: 'search', source, params: { text: '曲目' } }, () => fixture)
    assert.equal(data.list[0].releaseDate, expected)
  })
}
