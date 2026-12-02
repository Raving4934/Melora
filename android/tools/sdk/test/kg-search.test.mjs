import assert from 'node:assert/strict'
import test from 'node:test'
import { sdkWithFixture } from './helpers/shipped-sdk.mjs'

const search = { action: 'search', source: 'kg', params: { text: 'fixture', page: 1, limit: 30 } }

const song = (id, fields = {}) => ({
  Audioid: id,
  FileHash: `hash-${id}`,
  OriSongName: `song-${id}`,
  Suffix: '',
  AlbumName: 'album',
  AlbumID: 'album-id',
  Duration: 120,
  Singers: [{ name: 'artist' }],
  FileSize: 0,
  HQFileSize: 0,
  SQFileSize: 0,
  ResFileSize: 0,
  Grp: [],
  ...fields,
})

const fallbackSearch = (lists) => sdkWithFixture(search, url => {
  if (url.hostname === 'mobilecdn.kugou.com') return { data: { info: [], total: 0 } }
  assert.equal(url.hostname, 'songsearch.kugou.com')
  return { error_code: 0, data: { lists, total: lists.length } }
})

test('Kugou fallback keeps the distinct songs inside each result group in source order', async () => {
  const { requests, data } = await fallbackSearch([
    song(1, { Grp: [song(2), song(3)] }),
    song(4, { Grp: [song(5)] }),
  ])
  assert.equal(requests.length, 2)
  assert.deepEqual(data.list.map(item => item.songmid), ['1', '2', '3', '4', '5'])
})

test('Kugou fallback deduplicates song identities without discarding new children of a repeated parent', async () => {
  const { data } = await fallbackSearch([
    song(1, { Grp: [song(1), song(2)] }),
    song(2, { Grp: [song(3), song(1)] }),
    song('1', { Grp: [song(4)] }),
  ])
  assert.deepEqual(data.list.map(item => item.songmid), ['1', '2', '3', '4'])
})

test('Kugou fallback accepts results with absent or empty grouping metadata', async () => {
  const { data } = await fallbackSearch([
    song(1, { Grp: undefined }),
    song(2, { Grp: null }),
    song(3),
  ])
  assert.deepEqual(data.list.map(item => item.songmid), ['1', '2', '3'])
})

test('Kugou primary search still returns directly without requesting the fallback', async () => {
  const { requests, data } = await sdkWithFixture(search, url => {
    assert.equal(url.hostname, 'mobilecdn.kugou.com')
    return { data: { total: 1, info: [{
      audio_id: 7, hash: 'primary-hash', songname: 'primary', singername: 'artist',
      album_name: 'album', album_id: 'album-id', duration: 120, filesize: 0,
    }] } }
  })
  assert.equal(requests.length, 1)
  assert.deepEqual(data.list.map(item => item.songmid), ['7'])
})
