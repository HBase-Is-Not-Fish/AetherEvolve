/**
 * Tiny OpenAI-compatible stub for the 0.0.8.0 execution-observability browser smoke.
 * It scripts one Act tool call + final answer and one Review read-only re-check + JSON pass.
 */
const http = require('node:http');

function json(response, status, payload) {
  const body = JSON.stringify(payload);
  response.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
  });
  response.end(body);
}

function readJson(request) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    request.on('data', (chunk) => chunks.push(chunk));
    request.on('end', () => {
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}'));
      } catch (error) {
        reject(error);
      }
    });
    request.on('error', reject);
  });
}

function startObservabilityStub() {
  return new Promise((resolve, reject) => {
    let actCalls = 0;
    let reviewCalls = 0;
    const server = http.createServer(async (request, response) => {
      try {
        const url = new URL(request.url || '/', 'http://127.0.0.1');
        if (request.method === 'GET' && (url.pathname === '/v1/models' || url.pathname === '/models')) {
          return json(response, 200, {
            object: 'list',
            data: [
              {
                id: 'obs-ui-model',
                object: 'model',
                owned_by: 'aether-observability-test',
                context_length: 32768,
                architecture: { input_modalities: ['text'] },
              },
            ],
          });
        }
        if (request.method === 'POST' && url.pathname.endsWith('/chat/completions')) {
          const body = await readJson(request);
          const messages = Array.isArray(body.messages) ? body.messages : [];
          const system = String(messages[0]?.content || '');
          const isReview = system.includes('final verification reviewer');
          const count = isReview ? reviewCalls++ : actCalls++;
          let message;
          let finishReason;
          let countedText;
          if (count === 0) {
            message = {
              role: 'assistant',
              content: null,
              tool_calls: [
                {
                  id: `call_obs_${isReview ? 'review' : 'act'}_1`,
                  type: 'function',
                  function: { name: 'system-info', arguments: '{}' },
                },
              ],
            };
            finishReason = 'tool_calls';
            countedText = '{"tool":"system-info"}';
          } else if (isReview) {
            const content = JSON.stringify({
              verdict: 'pass',
              reason: 'fresh read-only system-info re-check passed (observability UI smoke)',
            });
            message = { role: 'assistant', content };
            finishReason = 'stop';
            countedText = content;
          } else {
            const content = 'OBS_UI_FINAL_ANSWER：已通过 system-info 读取当前节点真实信息并完成回答。';
            message = { role: 'assistant', content };
            finishReason = 'stop';
            countedText = content;
          }
          const promptTokens = Math.max(10, Math.ceil(JSON.stringify(messages).length / 4));
          const completionTokens = Math.max(5, Math.ceil(String(countedText || '').length / 4));
          return json(response, 200, {
            id: `chatcmpl-obs-${isReview ? 'review' : 'act'}-${count + 1}`,
            model: body.model || 'obs-ui-model',
            choices: [{ index: 0, message, finish_reason: finishReason }],
            usage: {
              prompt_tokens: promptTokens,
              completion_tokens: completionTokens,
              total_tokens: promptTokens + completionTokens,
              prompt_tokens_details: { cached_tokens: 0 },
              completion_tokens_details: { reasoning_tokens: 0 },
            },
          });
        }
        if (request.method === 'GET' && url.pathname === '/health') {
          return json(response, 200, { ok: true, model: 'obs-ui-model' });
        }
        json(response, 404, { error: { message: 'not found', type: 'not_found' } });
      } catch (error) {
        if (!response.headersSent) {
          json(response, 500, { error: { message: String(error.message || error) } });
        } else {
          response.destroy();
        }
      }
    });
    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const address = server.address();
      resolve({
        baseUrl: `http://127.0.0.1:${address.port}/v1`,
        close: () => new Promise((done) => server.close(() => done())),
        counts: () => ({ act: actCalls, review: reviewCalls }),
      });
    });
  });
}

module.exports = { startObservabilityStub };
