import assert from 'node:assert/strict'
import test from 'node:test'
import { sdkWithFixture } from './helpers/shipped-sdk.mjs'

const flac = 'level:flac,bitrate:2000,format:flac,size:18.2m'
const mp3 = 'level:mp3,bitrate:128,format:mp3,size:3.0m'
const searchSong = (id, fields = {}) => ({
  MUSICRID: `MUSIC_${id}`, SONGNAME: `歌曲 ${id}`, ARTIST: '甲&乙', ALBUM: '合集', DURATION: '180',
  N_MINFO: `${mp3};${flac}`, ...fields,
})

async function searchPage(page, rows) {
  const { requests, data } = await sdkWithFixture(
    { action: 'search', source: 'kw', params: { text: 'fixture', page, limit: 3 } },
    url => {
      assert.equal(url.hostname, 'search.kuwo.cn')
      assert.equal(url.searchParams.get('pn'), String(page - 1))
      assert.equal(url.searchParams.get('rn'), '3')
      return { TOTAL: '7', SHOW: String(rows.length), abslist: rows }
    },
  )
  assert.equal(requests.length, 1)
  assert.equal(data.page, page)
  assert.equal(data.rawCount, rows.length)
  assert.equal(data.total, 7)
  assert.equal(data.allPage, 3)
  return data.list
}

test('Kuwo search keeps valid rows when the page has missing quality or unavailable tracks', async () => {
  const first = await searchPage(1, [searchSong(1, { N_MINFO: undefined }), null, searchSong(3)])
  assert.deepEqual(first.map(item => item.songmid), ['1', '3'])
  assert.deepEqual(first[0].types, [])
  assert.equal(first[1].singer, '甲、乙')
  assert.deepEqual(first[1].types.map(item => item.type), ['flac', '128k'])

  const second = await searchPage(2, [searchSong(4, { SONGNAME: '' }), searchSong(5, { MUSICRID: {} }), null])
  assert.deepEqual(second, [])

  const last = await searchPage(3, [searchSong(7, { N_MINFO: {} })])
  assert.deepEqual(last.map(item => item.songmid), ['7'])
  assert.deepEqual(last[0]._types, {})
})

test('Kuwo playlists keep member identities, raw counts and next pages beside usable details', async () => {
  const track = (id, fields = {}) => ({ id, name: `歌曲 ${id}`, duration: 180, N_MINFO: flac, ...fields })
  const pages = [
    { members: [track(1, { N_MINFO: undefined }), track(2, { name: '' })], details: ['1'], ids: ['1', '2'] },
    { members: [null, track(4)], details: ['4'], ids: [null, '4'] },
    { members: [track(5, { N_MINFO: 0 })], details: ['5'], ids: ['5'] },
  ]
  for (const [index, fixture] of pages.entries()) {
    const { requests, data } = await sdkWithFixture(
      { action: 'playlistSongs', source: 'kw', params: { id: '42', page: index + 1 } },
      url => {
        assert.equal(url.hostname, 'nplserver.kuwo.cn')
        assert.equal(url.searchParams.get('pn'), String(index))
        return { result: 'ok', rn: 2, total: 5, title: '原始歌单', musiclist: fixture.members }
      },
    )
    assert.equal(requests.length, 1)
    assert.equal(data.page, index + 1)
    assert.equal(data.allPage, 3)
    assert.equal(data.rawCount, fixture.members.length)
    assert.deepEqual(data.memberIds, fixture.ids)
    assert.deepEqual(data.list.map(item => item.songmid), fixture.details)
  }
})

test('酷我专辑和歌单专辑入口按相同曲序保留原始分页和缺失成员', async () => {
  const tracks = [{ id: '1', name: '甲', artist: '歌手', duration: '191', N_MINFO: flac }, null, { id: 3, name: '乙', formats: 'MP3128|MP3H|ALFLAC|' }]
  for (const page of [1, 2, 3]) {
    const rows = tracks.slice((page - 1) * 2, page * 2)
    const { data } = await sdkWithFixture(
      { action: 'collectionSongs', source: 'kw', params: { kind: 'album', id: '1290', page, limit: 2 } },
      url => {
        assert.equal(url.searchParams.get('albumid'), '1290')
        assert.equal(url.searchParams.get('pn'), String(page - 1))
        assert.equal(url.searchParams.get('rn'), '2')
        return { albumid: '1290', name: '专辑', songnum: '3', musiclist: rows }
      },
    )
    assert.equal(data.rawCount, rows.length)
    assert.equal(data.allPage, 2)
    assert.deepEqual(data.list.map(s => s.songmid), rows.filter(Boolean).map(s => String(s.id)))
    if (page === 2) assert.deepEqual(data.list[0].types.map(t => t.type), ['flac', '320k', '128k'])
    if (page === 1) {
      assert.equal(data.list[0].interval, '03:11')
      assert.equal(data.list[0].types[0].type, 'flac')
    }
  }
  const { data } = await sdkWithFixture(
    { action: 'playlistSongs', source: 'kw', params: { id: 'digest-13__1290', page: 1 } },
    () => ({ albumid: '1290', name: '专辑', songnum: '3', musiclist: tracks }),
  )
  assert.deepEqual(data.memberIds, ['1', null, '3'])
  assert.equal(data.limit, 1000)
  assert.equal(data.playlistName, '专辑')
  assert.deepEqual(data.list.map(s => s.songmid), ['1', '3'])
})
