# FOSS Android client inspection for AI Chat

Inspected source during planning, November 5–6, 2026. These are reference findings,
not donor build, device or network acceptance. Vox's implementation remains Java
with its existing embedded tsnet node; no donor Gradle project, cloud client,
local tool-execution engine or AGPL code is imported.

- [Maid Native](https://github.com/HatsyRei/maid-native/tree/fda789dc7273ba8831c30eb5daeeac0505062a73)
  is MIT licensed. `OpenAiClient.kt`, `Composer.kt`, `AttachmentStore.kt` and
  `Http.kt` demonstrate custom OpenAI endpoints, cancellable streaming, image
  picking, attachment previews and private storage. The inspected implementation
  has no camera capture action or incoming Android Share handler. Its text-file
  scope does not provide PDF/DOCX support. Enforce byte limits while reading,
  rather than only checking an already-copied file afterward.
- [RikkaHub](https://github.com/rikkahub/rikkahub/tree/f958af6a1a4a16dd8c1ac4138662a838b590e6c5)
  is AGPL-3.0 licensed. `ChatAttachmentPicker.kt` shows TakePicture, FileProvider
  and multi-document flows. The provider API has an injectable HTTP client, but
  full request/stream logging is unsuitable for Vox chat content. Preserve a
  pending capture across process recreation rather than only in UI memory.
- [GPTMobile](https://github.com/chocydar/GPTMobile/tree/e91e61e30b195988f9bf83d0f48eedd38276f267)
  is GPL-3.0 licensed and supplies another native custom-endpoint/history design.
  Its SDK-created clients still use ordinary Android networking.
- [ChatterUI](https://github.com/Vali-98/ChatterUI/tree/1753a4ab86d8e78aa0b7985ab7ffd5bae1571dcb)
  is AGPL-3.0 and React Native. It explicitly supports LM Studio, but its runtime
  is a poor fit for Vox. The inspected SSE parser handled network chunks without
  retaining split records; Vox tests arbitrary stream and UTF-8 fragmentation.

None of the clients automatically uses another app's private embedded Tailscale
node. Vox therefore implements a fixed-route native transport and independent PC
helper, with original Java camera, encrypted staging and protocol/lifecycle code.
No Hermes profile or model text chooses the authenticated destination.

Runtime protocol references: [LM Studio OpenAI compatibility](https://lmstudio.ai/docs/developer/openai-compat),
[JIT and idle policy](https://lmstudio.ai/docs/developer/core/ttl-and-auto-evict),
[image inputs](https://lmstudio.ai/docs/python/llm-prediction/image-input).
The separate PC helper lists and pins its FOSS dependencies in its own package.
