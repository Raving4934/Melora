import { httpFetch } from '../../request'
import { catalogSong } from './util'

export default {
  limit: 30,

  musicSearch(str, page, limit) {
    return httpFetch(`http://search.kuwo.cn/r.s?client=kt&all=${encodeURIComponent(str)}&pn=${page - 1}&rn=${limit}&uid=794762570&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1&ft=music&cluster=0&strategy=2012&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1`)
  },

  search(str, page = 1, limit = this.limit, retryNum = 0) {
    if (retryNum > 2) return Promise.reject(new Error('try max num'))
    return this.musicSearch(str, page, limit).then(({ body: result, statusCode }) => {
      const total = parseInt(result?.TOTAL, 10)
      const rows = result?.abslist
      if (statusCode !== 200 || !Number.isFinite(total) ||
          (total > 0 && (!Array.isArray(rows) || (Number(result.SHOW) === 0 && rows.length === 0)))) {
        return this.search(str, page, limit, retryNum + 1)
      }
      const rawList = Array.isArray(rows) ? rows : []
      const list = rawList.map(item => catalogSong({
        id: typeof item?.MUSICRID === 'string' ? item.MUSICRID.replace(/^MUSIC_/, '') : item?.MUSICRID,
        name: item?.SONGNAME,
        artist: item?.ARTIST,
        album: item?.ALBUM,
        releaseDate: item?.RELEASEDATE || item?.RELEASE_DATE,
        albumId: item?.ALBUMID,
        duration: item?.DURATION,
        musicInfo: item?.N_MINFO,
      })).filter(Boolean)
      return { list, rawCount: rawList.length, total, allPage: Math.ceil(total / limit), limit, source: 'kw' }
    })
  },
}
