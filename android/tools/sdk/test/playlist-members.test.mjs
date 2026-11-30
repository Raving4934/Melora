import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import vm from 'node:vm'
import { createNative } from '../native-node.mjs'

const entry = await readFile(new URL('../entry.js', import.meta.url), 'utf8')
const dispatchSource = entry.slice(entry.indexOf('const QUALITY_ORDER'), entry.indexOf('let pendingResult'))
assert.ok(dispatchSource.includes('async function dispatch'), 'exercise the production SDK dispatch and normalization')

const playlistPage = async result => {
  const context = vm.createContext({ PLATFORMS: { kg: { songList: { getListDetail: async () => result } } } })
  vm.runInContext(dispatchSource, context)
  return JSON.parse(JSON.stringify(await context.dispatch('playlistSongs', 'kg', { id: 'fixture', page: 2 })))
}

test('playlistSongs keeps raw membership order, duplicates and unknown slots separately from details', async () => {
  const page = await playlistPage({
    list: [{ songmid: 9, name: 'available song' }],
    memberIds: [9, null, '8', 9, '', undefined, {}],
    rawCount: 7,
  })
  assert.deepEqual(page.memberIds, ['9', null, '8', '9', null, null, null])
  assert.deepEqual(page.list.map(song => song.songmid), ['9'])
  assert.equal(page.rawCount, 7)
  assert.equal(page.page, 2)
})

test('playlistSongs fallback reports only confirmed detail IDs and retains the missing raw count', async () => {
  const page = await playlistPage({
    list: [{ songmid: 'second' }, { songmid: '' }, { songmid: 7 }, { songmid: 'second' }],
    rawCount: 6,
  })
  assert.deepEqual(page.memberIds, ['second', '7', 'second'])
  assert.equal(page.rawCount, 6)
})

test('playlistSongs fallback validates raw identity before song normalization stringifies it', async () => {
  const page = await playlistPage({
    list: [42, {}, false, [7], null, '  '].map(songmid => ({ songmid })),
    rawCount: 6,
  })
  assert.deepEqual(page.memberIds, ['42'])
  assert.equal(page.rawCount, 6)
})

test('playlistSongs does not replace an explicit empty member list with detail identities', async () => {
  const page = await playlistPage({ list: [{ songmid: 'stale-detail' }], memberIds: [], rawCount: 1 })
  assert.deepEqual(page.memberIds, [])
  assert.equal(page.rawCount, 1)
})

const sdkBundle = await readFile(new URL('../../../app/src/main/assets/sdk/music-sdk.js', import.meta.url), 'utf8')

test('shipped Kugou playlist bridge preserves the returned page when it contradicts the request', async () => {
  const context = vm.createContext({
    __lxNative: {
      ...createNative(),
      http(payload) {
        const request = JSON.parse(payload)
        assert.equal(new URL(request.url).searchParams.get('page'), '2')
        const body = { status: 1, error_code: 0, data: { count: 4, page: 3, pagesize: 2,
          info: [{ audio_id: 9, hash: 'fixture', name: 'fixture' }] } }
        return JSON.stringify({ statusCode: 200, finalUrl: request.url,
          raw: Buffer.from(JSON.stringify(body)).toString('base64') })
      },
    },
  })
  vm.runInContext(sdkBundle, context, { filename: 'music-sdk.js' })
  context.__meloraInvoke(JSON.stringify({ action: 'playlistSongs', source: 'kg', params: { id: 'id_42', page: 2 } }))
  await new Promise(resolve => setImmediate(resolve))
  const response = JSON.parse(context.__meloraTake())
  assert.equal(response.ok, true, response.error)
  assert.equal(response.data.page, 3)
  assert.equal(response.data.allPage, 2)
})

test('playlistSongs only substitutes the requested page when the provider omitted it', async () => {
  for (const [returned, expected] of [[0, 0], [null, 2], [undefined, 2]]) {
    const page = await playlistPage({ list: [], memberIds: [], rawCount: 0, page: returned })
    assert.equal(page.page, expected)
  }
})

for (const source of ['kg', 'wy', 'tx', 'kw', 'mg']) {
  test(`shipped ${source} playlist member IDs cannot turn raw objects or booleans into trusted strings`, async () => {
    const ids = [42, {}, false, [7], null, '  ']
    const context = vm.createContext({
      __lxNative: {
        ...createNative(),
        http(payload) {
          const request = JSON.parse(payload)
          let body
          switch (source) {
            case 'kg':
              body = { status: 1, error_code: 0, data: { count: ids.length, page: 1, pagesize: 30,
                info: ids.map(audio_id => ({ audio_id, hash: 'fixture', name: 'fixture' })) } }
              break
            case 'wy':
              body = { code: 200, playlist: {
                trackIds: ids.map(id => ({ id })),
                tracks: ids.map(id => ({ id, name: 'fixture', dt: 1000 })),
              }, privileges: ids.map(id => ({ id, maxbr: 128000 })) }
              break
            case 'tx':
              body = { code: 0, subcode: 0, cdlist: [{ songnum: ids.length, songlist: ids.map(mid => ({
                mid, title: 'fixture', file: { size_128mp3: 0, size_320mp3: 0, size_flac: 0, size_hires: 0 },
                album: { mid: 'album', name: 'fixture' }, singer: [],
              })) }] }
              break
            case 'kw':
              body = { result: 'ok', total: ids.length, musiclist: ids.map(id => ({
                id, name: 'fixture', artist: '', album: '', N_MINFO: '',
              })) }
              break
            case 'mg':
              body = { code: '000000', data: { title: 'fixture', totalCount: ids.length,
                songList: ids.map(songId => ({ songId, songName: 'fixture' })) } }
              break
          }
          return JSON.stringify({ statusCode: 200, finalUrl: request.url,
            raw: Buffer.from(JSON.stringify(body)).toString('base64') })
        },
      },
    })
    vm.runInContext(sdkBundle, context, { filename: 'music-sdk.js' })
    context.__meloraInvoke(JSON.stringify({ action: 'playlistSongs', source, params: { id: source === 'kg' ? 'id_42' : '42' } }))
    await new Promise(resolve => setImmediate(resolve))
    const response = JSON.parse(context.__meloraTake())
    assert.equal(response.ok, true, response.error)
    assert.deepEqual(response.data.memberIds, ['42', null, null, null, null, null])
    assert.equal(response.data.rawCount, ids.length)
  })
}
