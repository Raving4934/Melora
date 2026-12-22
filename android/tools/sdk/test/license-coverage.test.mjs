import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const sdk = fileURLToPath(new URL('../', import.meta.url))
const assets = path.join(sdk, '../../app/src/main/assets')
const manifest = JSON.parse(readFileSync(path.join(assets, 'licenses/manifest.json'), 'utf8'))

test('SDK bundles require license coverage for every shipped package', async t => {
  const scratch = mkdtempSync(path.join(tmpdir(), 'melora-sdk-license-'))
  t.after(() => rmSync(scratch, { recursive: true, force: true }))
  const scratchSdk = path.join(scratch, 'android/tools/sdk')
  const scratchAssets = path.join(scratch, 'android/app/src/main/assets')
  mkdirSync(scratchSdk, { recursive: true })
  mkdirSync(path.join(scratchAssets, 'licenses'), { recursive: true })
  mkdirSync(path.join(scratchAssets, 'sdk'))
  for (const name of ['build.mjs', 'package.json', 'entry.js', 'bootstrap.js', 'src', 'compat']) {
    cpSync(path.join(sdk, name), path.join(scratchSdk, name), { recursive: true })
  }
  symlinkSync(path.join(sdk, 'node_modules'), path.join(scratchSdk, 'node_modules'), 'junction')
  const bundlePath = path.join(scratchAssets, 'sdk/music-sdk.js')
  const manifestPath = path.join(scratchAssets, 'licenses/manifest.json')
  const previousBundle = '// Previously built SDK\n'
  writeFileSync(bundlePath, previousBundle)

  const packaged = manifest.entries.filter(entry => entry.scope === 'packaged-js')
  assert.ok(packaged.some(entry => entry.packages?.length))
  for (const entry of packaged) {
    for (const name of entry.packages ?? []) {
      await t.test(name, () => {
        const entries = manifest.entries.map(record => record.id === entry.id
          ? { ...record, packages: record.packages.filter(dependency => dependency !== name) }
          : record)
        writeFileSync(manifestPath, JSON.stringify({ ...manifest, entries }))
        const result = spawnSync(process.execPath, [path.join(scratchSdk, 'build.mjs')], { encoding: 'utf8' })

        assert.equal(result.status, 1, result.stderr)
        assert.ok(result.stderr.includes(`JS bundle 有未归档的依赖: ${name}`), result.stderr)
        assert.equal(readFileSync(bundlePath, 'utf8'), previousBundle)
      })
    }
  }
})
