# WeChat image receiving and sending

The WeChat owner's private chat channel receives text, images, and multiple images in the same message, and can send back images that the task has explicitly exported. The images still belong to the original channel task; no new run state machine is created.

## Receiving

`WechatMessage.userContent()` merges the text content and keeps the original order of the image list. If a message containing only text items quotes an image, the image is taken from `ref_msg.message_item` and imported together with this question. When the message itself carries attachments, only this message's attachments are handled; when there is only a quote reference, the original image is looked up among the 512 most recent source records registered for the same WeChat binding and conversation. The original message is registered by `message_id` (when that is missing, by the first non-empty item-level `msg_id`), and a quote is matched by `svr_id` (when that is missing, by the quoted item's `msg_id`). Import atomically saves the path, size and SHA-256; after a restart the file is checked before it is handed to the task. When the original image is missing or has changed, the user is asked to send it again. `WechatChannel` first verifies that it is the owner's private chat of the current binding, and checks the message dedup ledger before downloading; group messages are not accepted. `WechatApi.downloadImage()` downloads from the WeChat CDN and decrypts according to iLink's AES-128-ECB / PKCS#7 rules.

The host `StoredWechatImages` stages the images one by one and, after Android decode bounds checking and any necessary scaling, calls the existing `Attachments.withTaskFiles` to import them into the current thread's workspace. Attachments still use the `AttachmentLines` format, so new tasks, answers to follow-up questions, the persistent queue and `read_file` all reuse the existing paths. When the main model does not support images, `read_file` reports the capability limit explicitly, following the existing logic.

Once the whole batch of images has been imported successfully, the WeChat pending ledger is first written atomically, then the batch is handed to the task, and finally the cursor is advanced. Replaying pending entries uses the original workspace paths without downloading again; the message is acknowledged only after the task has been persistently registered. A download or import failure writes a separate failure notice, and the message never degrades into a text task with missing images. An old import in progress during a pause, a rebinding or a stop rolls back this batch's files.

Mika's local resource limits: at most 10 images per message, at most 10 MiB per downloaded image (or the attachment size limit when that is smaller; the rules are in `ChannelImagePolicy`, shared by the four channels). These are client limits, not limits of the WeChat server. Inbound images must be decodable by Android, with at most 64 MiPixels of raw pixels, and decoding uses bounded sampling; images handed to the task are at most 5 MiB with a longest side of 4096 pixels. Ordinary PNG/JPEG/WebP keep their original bytes when no adjustment is needed; GIFs are imported as static images. WeChat media references and keys are not written into the task prompt, and CDN requests carry no bot authentication.

## Replying

A screenshot the user asks to have sent back can be saved as a PNG inside the workspace with the `savePath` of `phone_screenshot` / `web_screenshot`, and then exported by calling the existing `share_file`. A main model without vision can also save screenshots; screenshot protection and the screen access gate are the same as for the original tools.

`TaskService` picks images from the real `SharedFile` export records of this run, and does not parse arbitrary file paths in the final answer. `ResultDelivery` first persists separate delivery records for the text and for each image, then sends them item by item. `WechatChannel` only reads MediaStore export URIs, checks the size and the existing SHA-256, then calls `getuploadurl`, uploads the encrypted image, re-verifies the binding state, and sends an `image_item` through `sendmessage`.

An upload failure is recorded as Failed; when the image message has already been sent but the response is uncertain, it is recorded as Uncertain. Recovery only sends Pending items and never resends Delivered or Uncertain items; any image that failed or is uncertain keeps the whole batch from being recorded as all delivered. Each image itself is at most 10 MiB; a valid image format is checked by content signature.

## Verification entry points

- Core: `WechatImagesTest` verifies encryption interoperability, CDN upload and download, media request construction, authentication isolation, size limits and cancellation; `ScreenshotExportTest` verifies screenshot saving and protection.
- App JVM: `WechatImageFilesTest` and `WechatImageChannelTest` verify real file import, message replay, failure notices, binding changes and image replies; `ResultDeliveryTest`, `FileOutboxStoreTest` and `RunRecoveryTest` cover separate delivery and recovery after restart.
- Device: `WechatImagePreparationTest` checks Android image decoding and sampling. Without a device this test is only compiled, which does not mean it actually ran.
- WeChat integration testing: in the owner's private chat, send a single image, and text plus multiple images, and have Mika read them; request a screenshot and have it sent back; pause/rebind during a download; test failure handling and recovery after restart. This needs a real binding and a phone; the MockWebServer tests do not replace this acceptance.

The protocol is based on the [protocol document](https://github.com/Tencent/openclaw-weixin/blob/0ad1ae91347a938f52f1e4e2abd6dcda51e05f9e/docs/protocol_zh_CN.md) of Tencent's official plugin [Tencent/openclaw-weixin](https://github.com/Tencent/openclaw-weixin/tree/0ad1ae91347a938f52f1e4e2abd6dcda51e05f9e) and its upload/download and image message construction implementation. Mika connects with its own Kotlin client and adds no new OpenClaw runtime dependency.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
