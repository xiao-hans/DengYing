import dengying from 'libentry.so';
import { http } from '@kit.NetworkKit';
import { util } from '@kit.ArkTS';
import { hilog } from '@kit.PerformanceAnalysisKit';

const DOMAIN = 0x0000;
const TAG = 'HttpBridge';

/**
 * `:shared` `HttpTransport` 的 ArkTS 网络桥接执行器。
 *
 * 接收 Kotlin 侧经 NAPI 投递的请求 JSON（含 `id`、`method`、`url`、`body`、`headers`、`connectMs`、`readMs`、`binary`），通过系统 `http` 模块发起请求并将响应编码为 Base64 后调用 `submitHttpResult` 回注；请求失败统一回传 `status=0` 与空字符串。
 */
function decodeBase64(b64: string): ArrayBuffer {
  const helper = new util.Base64Helper();
  const bytes = helper.decodeSync(b64);
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
}

function encodeBase64(data: Object): string {
  const helper = new util.Base64Helper();
  if (typeof data === 'string') {
    const textBytes = new util.TextEncoder().encodeInto(data as string);
    return helper.encodeToStringSync(new Uint8Array(textBytes.buffer));
  }
  return helper.encodeToStringSync(new Uint8Array(data as ArrayBuffer));
}

/**
 * 将 HTTP 响应头对象编码为逐行 `name: value` 文本。
 *
 * 同名多值头拆分为独立多行而非逗号拼接（避免破坏 `set-cookie` 的 `Expires` 字段），由 Kotlin 侧再按 `; ` 合并。
 */
function encodeResponseHeaders(header: Object | undefined | null): string {
  if (header === undefined || header === null) {
    return '';
  }
  const record = header as Record<string, Object>;
  const lines: string[] = [];
  const names = Object.keys(record);
  for (let i = 0; i < names.length; i++) {
    const name = names[i];
    const value = record[name];
    if (Array.isArray(value)) {
      const values = value as Object[];
      for (let j = 0; j < values.length; j++) {
        lines.push(name + ': ' + String(values[j]));
      }
    } else if (value !== undefined && value !== null) {
      lines.push(name + ': ' + String(value));
    }
  }
  return lines.join('\n');
}

const STREAM_BINARY_FALLBACK_MAX_LIMIT = 20 * 1024 * 1024;

async function runStreamRequest(
  id: number,
  method: http.RequestMethod,
  url: string,
  headers: Record<string, string>,
  connectMs: number,
  readMs: number,
  bodyB64: string
): Promise<void> {
  const options: http.HttpRequestOptions = {
    method: method,
    header: headers,
    connectTimeout: connectMs,
    readTimeout: readMs,
  };
  if (bodyB64.length > 0) {
    options.extraData = decodeBase64(bodyB64);
  }

  const client = http.createHttp();
  let responseHeaders = '';
  let aborted = false;
  let finalStatus = 0;
  try {
    client.on('headersReceive', (header: Object) => {
      responseHeaders = encodeResponseHeaders(header);
    });
    client.on('dataReceive', (chunk: ArrayBuffer) => {
      if (aborted) {
        return;
      }
      const cont = dengying.submitHttpStreamChunk(id, chunk);
      if (cont === 0) {
        aborted = true;
        client.destroy();
      }
    });
    finalStatus = await client.requestInStream(url, options);
  } catch (err) {
    hilog.error(DOMAIN, TAG, 'stream request failed: %{public}s', JSON.stringify(err));
    finalStatus = 0;
  } finally {
    try {
      client.off('headersReceive');
      client.off('dataReceive');
    } catch (_ignored) {
    }
    client.destroy();
    try {
      dengying.submitHttpStreamEnd(id, aborted ? 0 : finalStatus, responseHeaders);
    } catch (inner) {
      hilog.error(DOMAIN, TAG, 'submitHttpStreamEnd failed: %{public}s', JSON.stringify(inner));
    }
  }
}

async function runRequest(jsonText: string): Promise<void> {
  hilog.info(DOMAIN, TAG, 'runRequest: %{public}s', jsonText.substring(0, 120));
  let id = 0;
  let binary = false;
  let stream = false;
  try {
    const req = JSON.parse(jsonText) as Record<string, Object>;
    id = Number(req['id']);
    binary = Boolean(req['binary']);
    stream = Boolean(req['stream']);
    const method = String(req['method']) as http.RequestMethod;
    const url = String(req['url']);
    const connectMs = Number(req['connectMs']);
    const readMs = Number(req['readMs']);
    const headers = req['headers'] as Record<string, string>;
    const bodyB64 = req['body'] ? String(req['body']) : '';

    if (stream) {
      await runStreamRequest(id, method, url, headers, connectMs, readMs, bodyB64);
      return;
    }

    const options: http.HttpRequestOptions = {
      method: method,
      header: headers,
      connectTimeout: connectMs,
      readTimeout: readMs,
      expectDataType: binary ? http.HttpDataType.ARRAY_BUFFER : http.HttpDataType.STRING,
      maxLimit: binary ? STREAM_BINARY_FALLBACK_MAX_LIMIT : undefined,
    };
    if (bodyB64.length > 0) {
      options.extraData = decodeBase64(bodyB64);
    }

    const client = http.createHttp();
    try {
      const response = await client.request(url, options);
      const payload = response.result ? encodeBase64(response.result) : '';
      const responseHeaders = encodeResponseHeaders(response.header);
      dengying.submitHttpResult(id, response.responseCode, binary ? 1 : 0, payload, responseHeaders);
    } finally {
      client.destroy();
    }
  } catch (err) {
    hilog.error(DOMAIN, TAG, 'request failed: %{public}s', JSON.stringify(err));
    try {
      if (stream) {
        dengying.submitHttpStreamEnd(id, 0, '');
      } else {
        dengying.submitHttpResult(id, 0, binary ? 1 : 0, '', '');
      }
    } catch (inner) {
      hilog.error(DOMAIN, TAG, 'submitHttpResult failed: %{public}s', JSON.stringify(inner));
    }
  }
}

export function registerHttpExecutor(): void {
  dengying.registerHttpExecutor((jsonText: string) => {
    runRequest(jsonText);
  });
  hilog.info(DOMAIN, TAG, '%{public}s', 'http executor registered');
}
