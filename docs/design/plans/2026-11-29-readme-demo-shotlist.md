# Shot list for the README and promotional material

Date: 2026-11-29 · Matching draft: `docs/design/prototypes/readme-draft/README.zh-CN.md` (the grey dashed boxes in the preview page; their numbers match this document; the draft shows one main case per category and writes the alternative cases as "You can also say")

## Criteria for choosing cases

Each case meets at least three of: **unique** (other phone agents can't do it or do it badly), **understood at a glance** (you can tell what is going on within 3 seconds), **everyday** (ordinary people run into it every week), **good-looking** (contrast, motion, and a clear result at the end). Hard requirement: **reliably reproducible**; only cases that work ten times out of ten shots make it in.

Not shot: the things everyone demos, like adding to a shopping cart, checking flights or reading trending news lists; things easily called freebie-farming or rule-breaking, like watching ads for a membership or greeting people in bulk.

## Common specification (all material follows this)

| Item | Requirement |
|---|---|
| Device | The same Android 14+ phone (needed for S4), new UI, light mode |
| Screen image | The same clean light wallpaper; status bar time and battery fixed, full signal, notifications cleared; system language matches the README language |
| Accounts | Dedicated demo accounts: chat history, orders and contacts are all clean demo content, so nothing needs blurring in the footage |
| Narrative | A one-line caption at the start with the user's own words → the process (may be sped up) → the result held for about 1 second |
| Honesty | Mark sped-up parts "2×", "4×"; where waiting was cut, mark "waiting cut" in a corner; no staged shots, no composited fake results |
| For the README | Animations (GIF or animated WebP; try WebP first, it is much sharper); hero 640 wide, ≤3 MB; the six-cell grid 9:16, 360 wide, each clip ≤12 seconds, ≤2 MB; small animations 1:1, 2–3 second loop, ≤800 KB |
| For social platforms | Export the same material separately as MP4 (1080×1920 portrait / 1920×1080 landscape), with captions |
| Two language sets | The Chinese version uses Chinese apps, the English version uses international apps, split the same way as the in-app case library (`app/src/main/assets/chat/empty_ideas.json`) |
| Files | Final cuts go in `docs/media/`, named `readme-<number>-<language>.<extension>`, for example `readme-s1-zh.webp` |

## 1. Hero demo

### Hero intro film (decided 2026-11-30, already in the draft)

- **Why the change**: H as a raw screen recording looked rough as the hero and told only one thing. The hero became a motion-design film we made ourselves, and H moved to "Operate any app" as an example.
- **How it is made**: `docs/design/prototypes/readme-draft/hero/hero.html` is a web animation; `render(t)` draws each frame for a given time; headless Chrome takes a screenshot frame by frame (the script is in the session scratch area; it calls `render` over CDP and then captures the screen), ffmpeg assembles the mp4, and img2webp compresses it into an animation. The real-device clips are re-cut from the original screen recordings without the speed badge and split into per-frame jpgs in `hero/real/` (screenshots in headless Chrome do not pick up new frames from a video element).
- **Final cut**: landscape 1280×720, 26-second loop; the README hero uses the full version with the intro (`docs/media/readme/hero.webp`, 26 seconds, 960 wide, 15 fps, 1.7 MB; the version without the intro, `?nointro=1`, starts too abruptly and was dropped; when capturing frame by frame the URL must include `?capture=1`, otherwise the page's autoplay overwrites the frame); `hero/hero.mp4` is the full version with the intro (26 seconds, 2.3 MB), kept for Bilibili and X.
- **Storyboard**: nebula opening "The AI assistant that lives in your phone" → a drawn explainer (01 say "compare three milk tea shops nearby and make a table" → 02 you keep scrolling your phone as usual while, in a green-framed background screen, it searches for shops and boxes them one by one → 03 the result table comes back to the chat, asking whether to place an order) → real-device recordings "Browsing the web, operating apps, doing the maths and drawing charts: each takes one sentence" (W1, A1, F1 side by side) → the capability ring "One sentence, hand it to Mika" with eight items → closing tagline and tags.
- **Constraints**: no third-party brands appear on screen (the delivery app, shop names and prices are all made-up generic looks); only draw what it can really do.

### H · Watch a show while it gets things done (now the example for "Operate any app")

- **What it says**: "It doesn't take over your screen". This is a shot unique to Mika that no one else can film.
- **Screen image**: the main screen plays a video full screen (or scrolls Xiaohongshu), and the person keeps watching; they say to the Mika capsule "order takeout from the same place as last time"; Mika's live small view appears in a corner, opens the delivery app in the background, picks the items, and stops before payment; the video never pauses; at the end "Done, waiting for you to confirm payment" pops up.
- **Preparation**: Meituan Waimai signed in, with one past order and a delivery address; Ask mode (it stops before payment).
- **Spec**: landscape 16:9 composite (phone centred, captions in the margins on both sides), or the raw portrait footage; 12–15 seconds, process at 4×.
- **English version**: reorder the last order on Uber Eats.
- **Shot and already in the draft** (takes/h, 31.1 seconds, the working part at 16×; animation 360 wide, 2.6 MB; MP4 540 wide): a Bilibili portrait video plays full screen; tap the capsule's "Type" → "New chat" → "美团上点一份上次那家的外卖" (order takeout on Meituan from the same place as last time); after about 2.5 minutes it stops at "Needs your OK: place order" (¥30.9), and then we tapped "Decline". The store's branch name is blurred; the 20 seconds of the person waiting before sending were cut. The live small view is in the capsule panel (in the middle of the screen), not in a corner. The foreground is a Bilibili video from "中国国家地理" (Chinese National Geography) with bullet comments, which raises copyright concerns; decide before it lands

## 2. Eight capability categories, one main case each

The README doesn't only cover "operating apps". Split by capability into eight categories, each with one main case made into an animation, plus alternatives. Too many animations make the page heavy; keep each clip within 1.5 MB.

| Category | Number | Main case (the user's own words) | Visual focus | Sign-in / preparation needed |
|---|---|---|---|---|
| Operate apps | A1 | ~~Do three things at once: "order a milk tea, play a song, check my parcel"~~ | Not shot (decided 2026-11-30); this cell in the draft uses A2 instead | — |
| | A2 | Looking at a list of cafés on Xiaohongshu, tap the capsule's "Ask about this screen": "save the top three to favourites on Dianping" | Invoked with the current screen attached; works across apps in the background | Dianping signed in. Shot and already in the draft under "Operate any app" (takes/a1, 34.4 seconds, the working part at 20×): the popular café list at the top of a Xiaohongshu search for "深圳咖啡探店" (Shenzhen café hopping); the three were saved after about 2 minutes 50 seconds, and the ending scrolls to where it explains how it chose between branches and shops with the same name. Uses the capsule instead of setting Mika as the default digital assistant; two stretches of the person waiting were cut |
| | A3 | "Sum up what the group chatted about today" | Scrolls through the chat history in the background, then summarises | WeChat (old footage exists; reuse it or reshoot) |
| Web | W1 | "Compare the prices, batteries and screens of the iPhone 17 Pro and the Xiaomi 17 Pro on the web, make it a table and send it to me" | The background browser goes through web pages → a table appears in the chat | No web sign-in needed. Shot (takes/w1, 22.7 seconds, done in about 3 minutes 40 seconds, waits at 12–40×), pending review. How it was shot: expand the task card, tap the small view to enlarge the web page, and at the end swipe the table sideways to reveal the second column. The original "compare prices and bad reviews of three robot vacuums" finished only 2/5 in 8 minutes and was dropped |
| | W2 | "Look at the issues opened on my GitHub repository this week, pick out the bugs and rank them" | Gets things done on websites you have signed in to | Sign in to GitHub in Mika's "Browser" (alternative: Bilibili "Watch later") |
| Files and computation | F1 | Send a bill: "see where my money went last month and draw a chart" | Python runs in the sandbox → a chart and conclusions come back | A demo bill CSV (demo data, noted on screen). Shot (takes/f1, 17 seconds, waits at 30×), pending review. The issue of the front desk reply not showing the chart has been fixed (DeskExchange adds the missing rendering of /workspace references, reading from the workspace of the subtask that the report came from) |
| | F2 | "Find this month's receipt photos in the gallery, combine them into a PDF and send it to me" | Reads the gallery → combines in the sandbox → file card | The gallery Pictures/MikaDemo already holds 4 demo receipts (printed "演示数据 · 非真实票据" (demo data · not a real receipt)). Shot (takes/f2, 17.7 seconds, done in about 70 seconds, waits at 16×), confirmed; in the draft it shares the "Files and computation" column with F1: since #971 added copy_media_to_workspace it no longer opens the gallery app; at the end, tap the file card and page through all 4 pages of the PDF. Two earlier test shoots (missing the import tool, tapping around the gallery for 6 minutes) were dropped |
| Generation | G1 | Send a photo: "change the background to a beach" | Original image → new image | Image model (OpenAI or Gemini) |
| | G2 | "Make a 5-second video from this photo" | The picture starts moving | Video model (Volcano Ark Seedance) |
| Calls and voice | V1 | A courier calls and Mika answers for you → summary + a WeChat follow-up draft | Live captions going back and forth | Realtime speech service (OpenAI Realtime or Doubao); a friend calls from another phone; verify #870 first |
| | V2 | "Call Master Wang and ask what time he can come tomorrow to fix the air conditioner" | Mika dials, talks, hangs up and reports back | Same as above; use a friend's number |
| | V3 | Dispatch tasks in a voice call with Mika while walking | For the promo film; the README can leave it out | Same as above |
| Phone data | D1 | "Move tomorrow afternoon's meeting to 4 o'clock and text the attendees" | No app opened, done in seconds; asks you before sending the texts | Grant all at once; a demo meeting and contacts, using your own second SIM or a friend's number |
| | D2 | "Which app did I use most this week?" | Reads screen time and gives a ranking in seconds | Grant all at once |
| Automation | T1 | "Do the check-ins on Taobao, JD.com and Alipay, and from now on do them automatically at 8 every day" | Items ticked one by one → a scheduled task appears | Taobao (signed in), JD.com, Alipay; shoot only the check-ins, not the ad watching |
| | T2 | "Tell me when this drops by more than 50 yuan" | A condition task card + preview of the next run | Taobao |
| Call it from anywhere | R1 | While out, send "check how many stars Mika has on GitHub now and send me a screenshot" in WeChat | The WeChat side receives text and a screenshot | Scan to bind in Settings > WeChat; avoid typing into WeChat (#749). Shot and already in the draft (takes/r1, 27.5 seconds, waits at 36×/22×): changed to "看看 GitHub 上 wangzan101/Mika 这个仓库现在多少 star，截图发我" (check how many stars the wangzan101/Mika repository on GitHub has now and send me a screenshot), which needs no sign-in (a JD.com order would need the recipient details blurred); WeChat is installed on the test phone; text and screenshot come back in about 2 minutes, and the ending opens the screenshot. Flaws: the "Background page running" capsule covers half a line of the reply and the right side of the enlarged screenshot; the screenshot is of the desktop version of the web page, with the file list still loading |
| | R2 | An AI assistant on the computer (Claude Code / Codex) gets the phone to do something with one sentence | Terminal on the left, phone screen on the right | The computer has Mika's Skill or CLI installed, the phone connected over USB. Shot and already in the draft (takes/r2, 33 seconds, landscape 1080p, waits at 3–4×): in the Claude desktop app, say "让手机上的 Mika 去汽车之家查这个月 SUV 销量前三" (have Mika on the phone look up this month's top three SUVs by sales on Autohome), dispatched through the CLI in companions/mika; on the phone, open the sidebar's "Background screens > Show the live screen" and enlarge it; left and right are aligned by the recording start time. Recording only the phone's main screen would give a static home page (the task runs on a background screen), which is why the first take was reshot |

Can be shot any time, no sign-in needed: W1, F1, F2, D2, L1, L2, R2.

## 3. Small animations

| Number | Screen image | Preparation | Status |
|---|---|---|---|
| L1 | Open an app with a splash ad; the ad flashes and is skipped | Turn on "Skip splash ads" in Settings | Shot with Autohome: the ad was skipped about 0.4 seconds after appearing (the log confirms Mika skipped it), pending review. Baidu dropped: the feed thumbnails are not fit to show, and its splash ads are unreliable |
| L2 | A hard-to-answer message arrives → tap the capsule's "Ask about this screen" → "how should I reply to this" → two or three reply suggestions | Floating capsule on; a model that can see images | Shot and already in the draft (takes/l2, 22 seconds, waits at 12×): another phone sends a real text "周日聚会你来吗？要不要我顺路接你" (Coming to the party on Sunday? Want me to pick you up on the way?), with the number blurred in three places. In the first two takes Mika took the greyed-out send button (named "无法发送", cannot send) to mean the phone couldn't send texts; fixed (user_screen.detail prompt: a control's name is only a label) |
| L3 | "Teach Mika" → demonstrate once → a skill card is generated | Pick a simple three- or four-step flow | Shot and already in the draft (takes/l3, 21.8 seconds): taught "view this month's SUV sales ranking on Autohome", three steps (open, sales ranking, SUV). Starting a demonstration returns to the home screen, where the weather widget showed the district; that was cut. The summarised skill wrongly says "scroll several times first in the demonstration", but there was no scrolling |
| L4 | "From now on, always less ice in my coffee" → a new entry appears on the memory page | None | Shot and already in the draft (takes/l4, 16.7 seconds). The first time, the front desk replied "noted" directly without saving it; fixed (front desk prompt: requests to remember something must be dispatched as a task) |

Spec: 1:1 or portrait, 2–3 second loop, original speed or 2×.

## 4. Other material

| Material | Where it is used | Notes |
|---|---|---|
| **Repository share card** (Social preview) | The image shown when the link is posted to X, WeChat or group chats | 1280×640. The repository **has none set now** and uses the image GitHub generates automatically. Use the nebula image with the tagline "The AI assistant that lives in your phone". Lowest cost, highest exposure, do it first. Done: `readme-draft/social-card.png` (source file social-card.html, exported at 1280×640 with headless Chrome). The nebula is redrawn to look like the app's home page, with generic icons for the eight capability categories and no other companies' app icons; still to be uploaded under the repository's Settings > Social preview |
| E · "Call it from anywhere" diagram | Promo film, Xiaohongshu image posts (this README section uses the two recordings R1 and R2 instead) | Phone in the centre, with six entry points in a ring around it: chat screen, capsule, power button, WeChat/Feishu, phone call, computer; in the nebula's art style; made as SVG, one version each for dark and light |
| 30–60 second promo film | X, Bilibili, WeChat Channels | Can be extended from the hero intro film (hero.html). Original plan: nebula opening → H gets things done while watching a show → V1 answers a call → W1 makes a table from the web → G1 edits an image → R1 dispatches a task from WeChat → closing tagline and download link |
| A 9-image post | Xiaohongshu | One cover (nebula + tagline), and one scenario per remaining image: large headline + phone screenshot |

## 5. Order

1. Share card and diagram: no shooting needed, do them first.
2. Shoot the ones that need no sign-in first: W1, F1, F2, D2, L1, L2, R2.
3. Shoot after signing in to the apps and websites: H, A1, A2, T1, T2, W2, R1.
4. The ones that need a friend's help or a model set up: V1, V2, D1, G1, G2.
5. Shoot the English version once the whole Chinese version is done.
6. When all the material is in, replace the placeholders in the draft, then land the README.

### Screenshots instead of screen recordings (decided 2026-11-30, already in the draft)

The image generation, calls and automation cells no longer use video; they use real-device screenshots instead (full screen, no frame, the same size and aspect ratio as the recordings in the other cells, 540-wide webp, in `takes/`):

- **G1 Image generation**: `g1a` (say "make a poster for the weekend book club…", and it asks about the venue as it works) + `g1b` (the poster comes out, with a PNG and an A4 PDF attached). The test phone has no image model configured, so a poster is used as the example; "change the background to a beach" moved to "You can also say".
- **V1 Answering and making calls**: `v1a` (the answer page: auto-answer standby, rules, opening line) + `v1b` (the dial page: fill in the number and the task to do). The log page has real numbers, so it wasn't used; the expanded call log wasn't captured.
- **T1 Automation**: `t1` ("every morning at 8, check the new issues opened for Mika on GitHub…" → a scheduled task runs every day at 08:00). The check-in sentence moved to "You can also say"; the duplicate issue example in the "Web" cell was replaced with searching headphone reviews.

### Layout adjustments (2026-11-30)

- The capability section has two tiers: Operate apps, Web, and Files and computation keep large rows (images all 150 wide, two images side by side); Generation, Calls, Phone data and Automation became a row of four small cards (one image each, 180 wide), and their "You can also say" items were merged into one list.
- The four animations `w1` `f1` `f2` `d2` had the empty home page at the start cut, starting from the frame where the message bubble appears (from 2.0 / 6.0 / 2.5 / 3.5 seconds respectively, recompressed at 10 fps).
- "Why Mika" moved below the hero video and became a row of five cells.
- The two demos in "Call it from anywhere" are sized by height (portrait 180, landscape 700); the table below keeps only what the demos don't show: floating capsule, long-pressing the power button, phone calls.
- Second half: the phone requirements keep one sentence, with the detailed table folded; the architecture diagram is folded. The whole page went from about 9100 pixels tall to about 7000.

### What goes into the repository (2026-11-30)

- The draft and the material that the README actually uses go into main: `README.zh-CN.md`, the webp files used from `takes/`, `hero/hero.webp`, `hero/hero.mp4`, `hero/hero.html`, and the share card. Images and links in the draft are written relative to the draft's directory, so opening the draft directly on GitHub shows the result.
- Not in the repository: `hero/real/` (real-device clips and per-frame jpgs, over 60 MB), the original screen recordings, old placeholder svgs, and the local preview page. To re-render the hero film, first re-export `hero/real/` from the original screen recordings with the editing parameters above.
- Replacing the Chinese README for real must be done together with the English `README.md` and the translations in each language: `ReadmeTranslationsTest` requires a translation's number of `##` sections and its local images to match the English version.

### The real replacement (2026-11-30)

- The draft has landed: `docs/readme/README.zh-CN.md` was replaced with the new version, the English `README.md` was rewritten with the same structure and images, and the six translations (Traditional Chinese, Japanese, Korean, Spanish, Turkish, Vietnamese) were rewritten to follow. The draft `README.zh-CN.md` was deleted.
- The material the README uses moved from the draft directory to `docs/media/readme/` and was renamed by content (for example `app-capsule-order.webp`, `files-bill-chart.webp`); `takes/` and `hero/hero.webp` no longer stay in the draft.
- The hero was switched back to the full version with the intro (2026-11-30). The English hero is still the film with the Chinese UI; when there is an English hero film, replace `hero.webp`. The new README no longer references the old gifs in `docs/media/`.

### The capability section becomes a 3×3 image grid (2026-11-30)

- The old large rows with the image on the left and text on the right: the body width on GitHub desktop is 838 pixels, and the 38% left column was only about 318, so two 150-wide images didn't fit and stacked vertically into a long strip; three rows came to about 2000 pixels tall, and the right column was a wall of text.
- Changed to one 3×3 image grid: all 9 images 220 wide; the category titles are spanning column headers (Operate apps and Files and computation each take two cells); each cell holds only the image, one sentence and one line of description. The "You can also say" items and small-print notes of the old rows were merged into one list grouped by category below the grid. The whole section went from about 2700 to about 2350 pixels.
- When changing this section in future, first render it at 838 pixels wide to check (render with `gh api markdown`, apply github-markdown-css, and set the body width to 838).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
