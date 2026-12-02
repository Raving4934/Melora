import assert from 'node:assert/strict'
import test from 'node:test'
import { sdkWithFixture } from './helpers/shipped-sdk.mjs'

const search = { action: 'search', source: 'mg', params: { text: 'fixture', page: 1, limit: 30 } }

const image = 'https://images.example.test/cover.jpg'
const fixtures = [
  ['img3 absolute URL', { img3: image }, image],
  ['img2 absolute URL without img3', { img2: image }, image],
  ['img1 absolute URL without larger images', { img3: '', img2: null, img1: image }, image],
  ['img3 relative path', { img3: '/covers/a.jpg' }, 'https://d.musicapp.migu.cn/covers/a.jpg'],
  ['img2 relative path', { img2: 'covers/a.jpg' }, 'https://d.musicapp.migu.cn/covers/a.jpg'],
  ['img1 protocol-relative URL', { img1: '//images.example.test/cover.jpg' }, image],
  ['img3 HTTP URL', { img3: 'http://images.example.test/cover.jpg' }, image],
  ['img2 HTTP URL', { img2: 'http://images.example.test/cover.jpg' }, image],
  ['img1 HTTP URL', { img1: 'http://images.example.test/cover.jpg' }, image],
  ['no artwork', {}, null],
  ['blank artwork', { img2: '  ' }, null],
  ['img3 remains preferred', { img3: image, img2: '/smaller.jpg', img1: '/smallest.jpg' }, image],
  ['img2 remains preferred over img1', { img2: image, img1: '/smallest.jpg' }, image],
]

for (const [description, fields, expected] of fixtures) {
  test(`Migu search normalizes the selected artwork: ${description}`, async () => {
    const { requests, data } = await sdkWithFixture(search, url => {
      assert.equal(url.hostname, 'jadeite.migu.cn')
      return { code: '000000', songResultData: { totalCount: 1, resultList: [[{
        songId: 'migu-song', copyrightId: 'copyright', name: 'song', album: 'album',
        albumId: 'album-id', singerList: [{ name: 'artist' }], duration: 120, ...fields,
      }]] } }
    })
    assert.equal(requests.length, 1)
    assert.equal(data.list.length, 1)
    assert.equal(data.list[0].songmid, 'migu-song')
    assert.equal(data.list[0].img, expected)
  })
}
