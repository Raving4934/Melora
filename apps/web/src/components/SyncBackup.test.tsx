import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, it } from 'vitest'
import { readBackupRecords } from '../lib/android-sync-records'
import { SyncBackup } from './SyncBackup'

beforeEach(() => {
  HTMLDialogElement.prototype.showModal = function () {
    this.setAttribute('open', '')
  }
  HTMLDialogElement.prototype.close = function () {
    this.removeAttribute('open')
  }
})

afterEach(() => {
  cleanup()
  localStorage.clear()
})

it('预览后仅在确认时合并安卓的最近播放', async () => {
  const song = { source: 'wy', songmid: '23', name: '测试歌曲', playedAt: 1_700_000_000_000 }
  const payload = new TextEncoder().encode(JSON.stringify({ library: { recents: [song] } }))
  const file = new File([payload], '本机导出的备份.json', { type: 'application/json' })
  Object.defineProperty(file, 'arrayBuffer', { value: async () => payload.buffer })
  render(<SyncBackup />)
  const input = screen.getByLabelText('备份文件')
  fireEvent.change(input, { target: { files: [file] } })
  expect(await screen.findByRole('dialog', { name: '合并备份' })).toBeInTheDocument()
  expect(screen.getByText(file.name)).toBeInTheDocument()
  expect(readBackupRecords().recents).toHaveLength(0)
  fireEvent.click(screen.getByRole('button', { name: '取消' }))
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  expect(readBackupRecords().recents).toHaveLength(0)
  fireEvent.change(input, { target: { files: [file] } })
  const merge = await screen.findByRole('button', { name: '合并导入' })
  fireEvent.click(merge)
  expect(await screen.findByText('已合并 1 项资料')).toBeInTheDocument()
  expect(readBackupRecords().recents[0]?.playedAt).toBe(song.playedAt)
})
