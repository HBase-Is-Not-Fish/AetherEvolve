const http = require('node:http');

function startStubServer() {
  return new Promise((resolve, reject) => {
    const server = http.createServer(async (request, response) => {
      try {
        const url = new URL(request.url || '/', 'http://127.0.0.1');
        if (request.method === 'GET' && (url.pathname === '/v1/models' || url.pathname === '/models')) {
          return json(response, 200, {
            object: 'list',
            data: [
              {
                id: 'ui-fast',
                object: 'model',
                owned_by: 'aether-test',
                context_length: 16384,
                architecture: { input_modalities: ['text'] },
              },
              {
                id: 'ui-vision',
                object: 'model',
                owned_by: 'aether-test',
                max_model_len: 32768,
                capabilities: { vision: true },
              },
            ],
          });
        }
        if (request.method === 'POST' && url.pathname.endsWith('/chat/completions')) {
          const body = await readJson(request);
          const model = body.model || 'ui-fast';
          const messages = Array.isArray(body.messages) ? body.messages : [];
          if (!['ui-fast', 'ui-vision'].includes(model)) {
            return json(response, 404, { error: { message: 'unknown model', type: 'invalid_request_error' } });
          }
          const lastMessage = lastUserMessage(messages);
          const last = lastMessage.text;
          const imageCount = lastMessage.images;
          const slow = last.startsWith('SLOW');
          const huge = last.startsWith('LONG');
          const markdown = last.startsWith('MARKDOWN_TEST');
          let answer = `多轮测试：收到「${last.slice(0, 80)}」。本次请求共带 ${messages.length} 条上下文消息，当前模型 ${model}。`;
          if (imageCount > 0) {
            answer = `${last.slice(0, 40)}：收到 ${imageCount} 张图片。本次请求共带 ${messages.length} 条上下文消息，当前模型 ${model}。`;
          } else if (markdown) {
            answer = [
              '## Markdown 响应',
              '',
              '这是 **加粗内容** 和 *斜体内容*，以及 `inline-code`。',
              '',
              '- 列表一',
              '- 列表二',
              '',
              '| 列A | 列B |',
              '| --- | --- |',
              '| 值1 | 值2 |',
              '',
              '[安全链接](https://example.com/markdown)',
              '',
              '<script>window.__aetherXss=1</script>',
            ].join('\n');
          } else if (huge) {
            answer = `LONG_ANSWER:${'长'.repeat(17_000)}`;
          } else if (slow) {
            answer = `开始输出慢速流。${Array.from({ length: 36 }, (_, index) => `片段${String(index + 1).padStart(2, '0')}。`).join('')}`;
          }
          const promptTokens = Math.max(1, Math.floor(messageContentLength(messages) / 4));
          const completionTokens = Math.max(1, Math.floor(answer.length / 4));
          if (!body.stream) {
            return json(response, 200, {
              id: 'chatcmpl-ui-stub',
              model,
              choices: [{ index: 0, message: { role: 'assistant', content: answer }, finish_reason: 'stop' }],
              usage: { prompt_tokens: promptTokens, completion_tokens: completionTokens, total_tokens: promptTokens + completionTokens },
            });
          }
          response.writeHead(200, {
            'Cache-Control': 'no-cache',
            Connection: 'close',
            'Content-Type': 'text/event-stream; charset=utf-8',
          });
          response.flushHeaders();
          const pieceSize = huge ? 2000 : 18;
          const pieces = answer.match(new RegExp(`.{1,${pieceSize}}`, 'gs')) || [''];
          for (const piece of pieces) {
            if (slow) await sleep(120);
            else if (!huge) await sleep(25);
            writeEvent(response, {
              id: 'chatcmpl-ui-stub',
              model,
              choices: [{ index: 0, delta: { content: piece }, finish_reason: null }],
            });
          }
          writeEvent(response, {
            id: 'chatcmpl-ui-stub',
            model,
            choices: [{ index: 0, delta: {}, finish_reason: 'stop' }],
            usage: {
              prompt_tokens: promptTokens,
              completion_tokens: completionTokens,
              total_tokens: promptTokens + completionTokens,
              prompt_tokens_details: { cached_tokens: 0 },
              completion_tokens_details: { reasoning_tokens: 0 },
            },
          });
          response.write('data: [DONE]\n\n');
          response.end();
          return;
        }
        if (request.method === 'GET' && url.pathname === '/health') {
          return json(response, 200, { ok: true, model: 'ui-fast' });
        }
        json(response, 404, { error: { message: 'not found', type: 'not_found' } });
      } catch (error) {
        if (!response.headersSent) json(response, 500, { error: { message: String(error.message || error) } });
        else response.destroy();
      }
    });
    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const address = server.address();
      resolve({
        baseUrl: `http://127.0.0.1:${address.port}/v1`,
        close: () => new Promise((done) => {
          if (typeof server.closeAllConnections === 'function') server.closeAllConnections();
          server.close(() => done());
        }),
      });
    });
  });
}

function sleep(ms) {
  return new Promise((done) => setTimeout(done, ms));
}

function json(response, status, body) {
  const payload = Buffer.from(JSON.stringify(body), 'utf8');
  response.writeHead(status, { 'Content-Length': payload.length, 'Content-Type': 'application/json; charset=utf-8' });
  response.end(payload);
}

function writeEvent(response, data) {
  response.write(`data: ${JSON.stringify(data)}\n\n`);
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

function lastUserMessage(messages) {
  for (let index = messages.length - 1; index >= 0; index -= 1) {
    const message = messages[index];
    if (message.role !== 'user') continue;
    if (Array.isArray(message.content)) {
      return {
        text: message.content.map((part) => part.text || '').filter(Boolean).join(' '),
        images: message.content.filter((part) => part.type === 'image_url').length,
      };
    }
    return { text: String(message.content || ''), images: 0 };
  }
  return { text: '', images: 0 };
}

function messageContentLength(messages) {
  return messages.reduce((total, message) => {
    if (typeof message.content === 'string') return total + message.content.length;
    if (Array.isArray(message.content)) {
      return total + message.content.reduce((sum, part) => sum + String(part.text || '').length, 0);
    }
    return total;
  }, 0);
}

module.exports = { startStubServer };
