import { expect, it } from 'vitest'
import { bookArtworkFromHome } from './book-artwork'
import type { BookHome } from './types'

it('只从首页已有条目提取已知专辑封面，保留第一个有效同 ID 封面', () => {
  const path = '/star/albumcover/180/1/40/3737698857.jpg'
  const home: BookHome = {
    channels: [
      {
        id: 'kw:book_18',
        title: '小说',
        sections: [
          {
            id: 'kw:book_18_1',
            title: '小编推荐',
            items: [
              ['kw:book_album_14593455', 'http://img1.kwcdn.kuwo.cn:81' + path],
              ['kw:book_album_14593455', 'https://img2.kuwo.cn' + path],
              ['kw:book_album_1', 'http://img4.kuwo.cn' + path],
              ['kw:book_album_2', 'https://img4.kuwo.cn.example' + path],
              ['kw:book_album_3', 'https://example.img4.kuwo.cn' + path],
              ['kw:book_album_4', 'http://img1.kwcdn.kuwo.cn:8080' + path],
              ['kw:book_album_5', 'http://img1.kwcdn.kuwo.cn:81/elsewhere.jpg'],
              ['kw:album_6', 'https://img4.kuwo.cn' + path],
            ].map(([id, coverUrl]) => ({
              id,
              coverUrl,
              providerId: 'kw',
              category: '有声专辑',
              title: '书名',
              description: '',
              trackCount: 0,
            })),
          },
        ],
      },
    ],
    ranks: [],
  }

  expect([...bookArtworkFromHome(home)]).toEqual([
    ['kw:book_album_14593455', 'https://img1.kuwo.cn' + path],
    ['kw:book_album_1', 'https://img4.kuwo.cn' + path],
  ])
})
