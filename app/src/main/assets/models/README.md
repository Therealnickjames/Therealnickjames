# Wake word ONNX models

This directory is used by `OnnxWakeWordEngine` (Android) to run openWakeWord locally via ONNX Runtime.

## Files

- `melspectrogram.onnx`
  - Preprocessing model: converts raw 16kHz PCM audio into mel-spectrogram frames.
- `embedding_model.onnx`
  - Shared embedding model: converts mel-spectrogram windows into 96-dim speech embeddings.
- `hey_jack.onnx`
  - Wake word classifier.

## `hey_jack.onnx` status

We still need to train a custom wake word model for **"hey jack"**.

For now, `hey_jack.onnx` is a temporary stand-in copied from the openWakeWord release model:
- `hey_jarvis_v0.1.onnx` (from openWakeWord v0.5.1 release assets)

Replace this file with a real `hey_jack.onnx` once training/export is complete.

## Model sources

The preprocessing/embedding models and the temporary wake word model come from openWakeWord release assets:
- https://github.com/dscripka/openWakeWord/releases/tag/v0.5.1
