// Identical artifacts on Android and Web; verify SHA-256 before installation.
// Do not ship models as app assets or silently download a second variant.
// bytes — точный размер файла в байтах (сверен 2026-12-10 с источниками).
// Сегментация — единственная FP32-конверсия pyannote из whiscribe-diarization:
// INT8-вариант не работает на Android ORT 1.22.0 (ORT_NOT_IMPLEMENTED ConvInteger),
// поэтому общий для платформ комплект — FP32 + ReDimNet2 B3 (~24,0 МБ).
export const DIARIZATION_MODELS = [
  { id: 'pyannote-segmentation-3.0.onnx', bytes: 5_992_913, url: 'https://huggingface.co/s1lvrn0/whiscribe-diarization/resolve/ed1139a/pyannote-segmentation-3.0.onnx', sha256: '220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079' },
  { id: 'redimnet2-b3-vox2-lm.onnx', bytes: 18_041_088, url: 'https://huggingface.co/s1lvrn0/whiscribe-diarization/resolve/ed1139a/redimnet2-b3-vox2-lm.onnx', sha256: '4778b1e84c49d7e3dc0ee5caf6aef69a357f42a8f73d38b42cb39bf39024e452' },
] as const;
