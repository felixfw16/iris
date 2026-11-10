// Gemma dan Qwen dimuat bergantian agar VRAM tidak penuh. Whisper tinggal di CPU.
import {
  AutoProcessor, Gemma4ForConditionalGeneration, InterruptableStoppingCriteria, Qwen3_5ForConditionalGeneration,
  RawImage, TextStreamer, env, pipeline,
} from 'https://cdn.jsdelivr.net/npm/@huggingface/transformers@4.3.2/dist/transformers.min.js';

// Salinan lokal dari unduh_llm.py dipakai jika ada; jika tidak, unduh dari Hugging Face dan simpan di cache.
env.allowLocalModels = true;
env.localModelPath = `${self.location.origin}/hf/`;
const ready = fetch('/hf/onnx-community/gemma-4-E2B-it-ONNX/config.json', { method: 'HEAD' }).then((r) => { env.useBrowserCache = !r.ok; });

const MODELS = {
  gemma: {
    id: 'onnx-community/gemma-4-E2B-it-ONNX', revision: '6f21c99d7e18237f8d2ce92aadfdbfeba877f63a',
    cls: Gemma4ForConditionalGeneration, options: { dtype: 'q4f16' },
    process: (processor, prompt, image, audio) => processor(prompt, image, audio, { add_special_tokens: false }),
  },
  qwen: {
    id: 'onnx-community/Qwen3.5-0.8B-ONNX', revision: '8fe9dbe3fb39fe902e18df9be84b6a0ac77ae0f6',
    cls: Qwen3_5ForConditionalGeneration, options: { dtype: 'q4f16' },
    process: (processor, prompt, image) => processor(prompt, image),
  },
};

let active = null, activeName = null, whisper = null;
const stopping = new InterruptableStoppingCriteria();
const send = (type, payload = {}) => self.postMessage({ type, ...payload });

async function load(name, requestId) {
  if (activeName === name) return active;
  if (active) {
    await active.model.dispose();
    active = activeName = null;
  }
  const spec = MODELS[name];
  const started = performance.now();
  const progress_callback = (info) => {
    if (info.status === 'progress_total') send('progress', { requestId, name, percent: info.progress, loaded: info.loaded, total: info.total });
  };
  const processor = await AutoProcessor.from_pretrained(spec.id, { revision: spec.revision });
  const model = await spec.cls.from_pretrained(spec.id, { ...spec.options, revision: spec.revision, device: 'webgpu', progress_callback });
  active = { processor, model };
  activeName = name;
  send('loaded', { requestId, name, loadMs: performance.now() - started });
  return active;
}

async function generate({ requestId, name, prompt, imageBlob, audio, maxTokens }) {
  const { processor, model } = await load(name, requestId);
  stopping.reset();
  const content = [];
  if (imageBlob) content.push({ type: 'image' });
  if (audio) content.push({ type: 'audio' });
  content.push({ type: 'text', text: prompt });
  const text = processor.apply_chat_template([{ role: 'user', content }], { enable_thinking: false, add_generation_prompt: true });
  const image = imageBlob ? await RawImage.fromBlob(imageBlob) : null;
  const preparedAt = performance.now();
  const inputs = await MODELS[name].process(processor, text, image, audio ?? null);

  let firstTokenAt = null, tokens = 0;
  const streamer = new TextStreamer(processor.tokenizer, {
    skip_prompt: true, skip_special_tokens: true,
    token_callback_function: () => { firstTokenAt ??= performance.now(); tokens += 1; },
    callback_function: (chunk) => send('token', { requestId, name, chunk }),
  });
  const outputs = await model.generate({ ...inputs, max_new_tokens: maxTokens, do_sample: false, streamer, stopping_criteria: stopping });
  const doneAt = performance.now();
  const answer = processor.batch_decode(outputs.slice(null, [inputs.input_ids.dims.at(-1), null]), { skip_special_tokens: true })[0];
  send('done', {
    requestId, name, answer: answer.replace(/<think>[\s\S]*?<\/think>/g, '').trim(),
    metrics: {
      inputTokens: inputs.input_ids.dims.at(-1), outputTokens: tokens,
      ttftMs: firstTokenAt === null ? null : firstTokenAt - preparedAt,
      totalMs: doneAt - preparedAt,
      tokensPerSec: tokens > 1 ? (tokens - 1) / ((doneAt - firstTokenAt) / 1000) : null,
    },
  });
}

async function transcribe({ requestId, audio }) {
  whisper ??= await pipeline('automatic-speech-recognition', 'onnx-community/whisper-tiny', {
    dtype: { encoder_model: 'q8', decoder_model_merged: 'q8' }, device: 'wasm',
  });
  const started = performance.now();
  const { text } = await whisper(audio, { language: 'indonesian', task: 'transcribe', chunk_length_s: 30 });
  send('transcript', { requestId, text: text.trim(), ms: performance.now() - started });
}

// Antrean: permintaan yang datang saat model dimuat harus menunggu, bukan memuat model untuk kedua kali.
let queue = ready;
self.onmessage = ({ data }) => {
  if (data.type === 'stop') { stopping.interrupt(); return; }
  queue = queue.then(async () => {
    try {
      if (data.type === 'generate') await generate(data);
      if (data.type === 'transcribe') await transcribe(data);
    } catch (error) {
      console.error(error);
      send('error', { requestId: data.requestId, name: data.name, message: String(error?.message ?? error) });
    }
  });
};
