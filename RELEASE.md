Model files for the app's Malay caption translation (downloaded by the app, SHA-256 checked). Not an app release.

- `t5-ms-encoder-int8.onnx`, `t5-ms-decoder-int8.onnx`: Mesolitica `translation-t5-small-standard-bahasa-cased-v2` (Hugging Face), converted to ONNX (opset 17) and quantised to int8 dynamic.
- `t5-ms-vocab.tsv`: its SentencePiece vocabulary (piece, score, type).

The upstream model page states no licence; provided for personal use. See docs/CAPTIONS.md.
