import * as ort from 'onnxruntime-web';
import { diarize, FRAMES, WINDOW } from './core';
const send = self.postMessage.bind(self) as unknown as (message: unknown, transfer?: Transferable[]) => void;

// Reuse the ORT Web dependency/version already resolved by OCR/Transformers.
// WASM-артефакты лежат локально в /ort/runtime/ (копия dist установленного
// onnxruntime-web, версия совпадает с импортом) — без CDN, офлайн после
// первого использования (runtime-кэш SW). Явный wasmPaths обязателен: bundle-
// сборка ORT делает runtime-import загрузчика, который бандлер не отслеживает.
self.onmessage = async ({data}: MessageEvent<{pcm: Float32Array<ArrayBuffer>; models: ArrayBuffer[]}>) => {
  const {pcm, models} = data;
  let segmentation: ort.InferenceSession | undefined, embedding: ort.InferenceSession | undefined;
  let turns: Awaited<ReturnType<typeof diarize>> = [], warning: string | undefined;
  try {
    // BASE_URL может быть относительным ('./'), а location воркера — это его чанк
    // в /assets/: резолвим от корня origin, чтобы получить <origin>/<base>/ort/runtime/.
    ort.env.wasm.wasmPaths = new URL(import.meta.env.BASE_URL + 'ort/runtime/', self.location.origin + '/').href;
    ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.min(4, navigator.hardwareConcurrency || 1) : 1;
    const options: ort.InferenceSession.SessionOptions = {executionProviders:['wasm'], graphOptimizationLevel:'all'};
    segmentation = await ort.InferenceSession.create(models[0], options);
    embedding = await ort.InferenceSession.create(models[1], options);
    if (segmentation.inputNames.length !== 1 || segmentation.outputNames.length !== 1 || embedding.inputNames.length !== 1 || embedding.outputNames.length !== 1) throw new Error('Unexpected ONNX model interface');
    const run = async (session: ort.InferenceSession, audio: Float32Array, dims: number[], expected: number[]) => {
      const input = new ort.Tensor('float32', audio, dims);
      let result: Awaited<ReturnType<ort.InferenceSession['run']>> | undefined;
      try {
        result = await session.run({[session.inputNames[0]]:input});
        const output = result[session.outputNames[0]];
        if (!output || output.type !== 'float32' || output.dims.length !== expected.length || output.dims.some((d,i)=>d!==expected[i])) throw new Error('Unexpected ONNX output shape');
        return Float32Array.from(output.data as Float32Array);
      } finally { for (const tensor of Object.values(result ?? {})) tensor.dispose(); input.dispose(); }
    };
    turns = await diarize(pcm, x => run(segmentation!,x,[1,1,WINDOW],[1,FRAMES,7]), x => run(embedding!,x,[1,x.length],[1,192]), fraction => send({type:'progress',fraction}));
  } catch (error) { warning = `Не удалось разделить спикеров: ${String((error as Error)?.message || error)}`; }
  finally {
    await segmentation?.release().catch(()=>{}); await embedding?.release().catch(()=>{});
    // Return the original PCM even on an inference error, so plain ASR survives.
    send({type:'done',pcm,turns,warning}, [pcm.buffer]);
  }
};
