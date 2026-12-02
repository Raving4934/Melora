import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import vm from 'node:vm'
import { createNative } from '../../native-node.mjs'

const bundle = await readFile(new URL('../../../../app/src/main/assets/sdk/music-sdk.js', import.meta.url), 'utf8')

// Exercise the exact asset shipped in the APK, replacing only the native HTTP boundary.
export async function sdkWithFixture(call, fixture, { expectError = false } = {}) {
  const requests = []
  const context = vm.createContext({
    __lxNative: {
      ...createNative(),
      http(payload) {
        const request = JSON.parse(payload)
        requests.push(request)
        const body = fixture(new URL(request.url), request)
        return JSON.stringify({
          statusCode: 200,
          finalUrl: request.url,
          raw: Buffer.from(JSON.stringify(body)).toString('base64'),
        })
      },
    },
  })
  vm.runInContext(bundle, context, { filename: 'shipped-music-sdk.js' })
  context.__meloraInvoke(JSON.stringify(call))
  await new Promise(resolve => setImmediate(resolve))
  const response = JSON.parse(context.__meloraTake())
  assert.equal(response.ok, !expectError, response.error)
  return { requests, data: response.data, error: response.error }
}
