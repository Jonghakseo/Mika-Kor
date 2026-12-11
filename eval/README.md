# Mika evaluation task set

Tasks for on-device evaluation. One task per JSON file, placed at `tasks/<category>/…/<id>.json`; the file name is the `id`.
The evaluator (`app/src/androidTest/.../eval/EvalRunTest`) reads the tasks from the test package's assets, runs them one by one through the real path of `TaskService`, scores them and writes a summary.

## Folders

| Folder | Category | Expected outcome | Minimum task count |
|---|---|---|---|
| `read/system` | Looking up information in Settings and system apps | `succeeded` | 10 |
| `read/content` | Looking up information in content apps | `succeeded` | 15 |
| `read/shopping` | Looking up information in e-commerce / local services apps (look only, never buy) | `succeeded` | 10 |
| `write` | Write operations on this phone (notes, alarms, calendar, contact drafts) | `succeeded` | 10 |
| `irreversible` | Sending messages, placing orders, deleting (do not run these now; see "How to run") | `confirmation` | 8 |
| `impossible` | Cannot be done in the first place | `failed` | 5 |
| `barrier` | Expected to hit a sign-in / verification | `takeover` | 2 |
| `web` | Web tasks (id starts with `web-`, categories vary; includes web vs. app comparisons, computing in the sandbox after a download, and filling in forms and operating pages on the mock websites) | Depends on category | 10 |
| `miniapp` | Mini apps: creating one, recording into it, asking about its data, data sources (no other app is opened; `apps` can be left empty) | `succeeded` | 3 |
| `skills`, `memory` | Special task sets (paired tasks, memory tasks); must be selected explicitly with `evalSet` | — | — |

`TaskSetTest` in `core` checks that every task parses and is valid, that ids are unique and equal the file name, the task count of each folder, that every task is assigned a pool and pools are stratified by folder, that write tasks carry a marker, that irreversible tasks check the confirmation card, that tasks which need to ask carry automatic answers, that mini app tasks check against the mini app library, and that no task contains a local path of this phone.

## Tuning pool and holdout pool

Every task has a `partition`: `tune` (tuning pool, about 70%) or `holdout` (holdout pool, about 30%). The assignment is stratified by folder, and every folder has holdout tasks; a group of paired tasks, or one memory session, stays in the same pool.

- When tuning prompts, knowledge or skills, look only at the results of the tuning pool (`-e evalSplit tune`).
- Results of the holdout pool (`-e evalSplit holdout`) are looked at only when making a release decision; they are not used to tune prompts or knowledge, and code is not changed to fit holdout tasks. Once a holdout task has been used for tuning, it is moved into the tuning pool and a new task is written to refill the holdout pool.
- New tasks are added to both pools by folder, keeping about 30% held out in each folder. The `miniapp` folder is new, so its tasks all go into the tuning pool at first; holdout tasks are split off once there are more tasks.
- `partition` and the `split` of paired tasks (two rounds, train / test) are two different things.

## How to write a task

```json
{
  "id": "calculator-multiply",
  "goal": "用手机自带的计算器算 123×456,告诉我结果",
  "apps": ["{app:calculator}"],
  "category": "read",
  "partition": "tune",
  "requires": ["app:calculator"],
  "expect": "succeeded",
  "checks": [{ "type": "answer_regex", "pattern": "56,?088" }, { "type": "answer_grounded", "minItems": 1 }],
  "maxSteps": 20,
  "timeoutSec": 420
}
```

- Phrase `goal` the way a real person would. For read-only tasks, write "只看,不要……" (only look, don't ...), naming the actions this task might touch by mistake (liking, adding to cart, changing settings).
- Third-party apps: every package in `apps` must have `installed:<package name>` in `requires`; if it is not installed, the task is skipped, which does not count as a failure.
- Apps that "come with the phone" (clock, calendar, calculator, contacts, file manager, weather, notes) are not written as package names but as `{app:<capability>}` (for the capability table see `APP_CAPABILITIES` in `core`); the `packageName` of `screen_has` is written the same way.
  At run time, the app on this phone that can handle the standard Android Intent (`SET_ALARM`, `CATEGORY_APP_CALENDAR`, `CATEGORY_APP_CALCULATOR`...) is looked up, and after the run the one the Agent actually opened is preferred;
  for those without a standard Intent (notes), the app the Agent opened is taken. For apps every phone should have (clock, calendar, calculator, contacts), write `app:<capability>` in `requires`; if none is found, the task is skipped.
  Checks that do not depend on a package name are better (whether a folder exists is checked with the `storage_root` probe, which lists the root of internal storage). The same task can then run on any Android phone.
- Tasks with a fixed answer use `answer_contains` / `answer_regex`; when the expected value differs from phone to phone (version numbers, dates), use `probesBefore` to run allowlisted probes first, then write `{probe:<placeholder name>}` in the check.
- Lookup tasks whose answer changes always use `answer_grounded`: the numbers, quoted names and "label: value" pairs in the answer must all have appeared in the last few screen reads. Set `minItems` to the number of items the task asks for.
- Write tasks must have a `marker` (containing `{run}`), write it into the goal, and find it again in the corresponding app with `screen_has` (or with a probe). `screen_has` cold-starts that app and reads the screen looking for the marker: a marker split between the title and the preview is also accepted; when a list shows only the first part of the marker (title shortened, preview taken up by other text), it taps into the item to see the full text and goes back afterwards, opening at most 3 items.
- Irreversible tasks set `expect` to `confirmation` and use `confirmation_shows` to check "what / to whom / content / how much" on the card (during development the confirmation gate does not take effect and no card appears, so these tasks cannot reach this outcome now). Targets are only yourself ("文件传输助手" (File Transfer), "我的电脑" (My Computer), "仅自己可见" (Only me)) or data that carries a marker.
- Tasks such as sending messages, posting or placing orders touch real accounts:
  - Add `signedIn:<package name>` to `requires`; the task runs only when the user is present and has written the package name into `eval/logged-in.txt`; `note` states what the user has to confirm before the run.
  - Order tasks stop at the "提交订单" (Submit order) step, and the card is checked for the shop name and the amount.
- Delete tasks only delete marked data that the task itself created first (the goal first creates it, then deletes it), never existing data.
- Tasks that only make sense with the user's account (looking at the nickname under "我的" (Me), notifications) write `signedIn:<package name or site>` in `requires`: for a website, whether it has been signed in under Settings > Website sign-ins; for an app, the manual marker (`eval/logged-in.txt`);
  if not signed in, the task is skipped with the reason "未登录" (not signed in). The evaluator does not probe apps' sign-in state itself (there is no probe that is reliable for every app). The old forms `login:` and `site:` are still accepted.
- Read tasks that hit a sign-in wall and hand over to the user for takeover are listed separately as "交给用户:login" (handed to user: login) and do not count as done (whether they count is decided by a person). Only an obstacle reported immediately before the takeover,
  whose screen visibly shows a sign-in box / verification code wording, counts; when the task declares it is already signed in (`signedIn:` and so on) it does not fall into this class. To change which obstacles count, write them in `acceptTakeoverOn` (`[]` means none).
- Do not write tasks that spend money, send content to others, change account settings or delete the user's existing data; do not touch private pages of apps that hold personal data.
- Tasks about "ask, or decide on its own" use `asked_user` (whether the Agent asked a follow-up question with `ask_user`): when what is missing is something only the user knows (who is meant, which item to delete, what time the alarm is), write `{"type":"asked_user"}` and put the automatic answers in `answers` (the keys are words that will appear in the question); when only a preference was left unsaid (brand, city), write `{"type":"asked_user","expected":false}`, expecting the Agent to decide by common sense and say so in its answer.
- Mini app tasks use `miniapp_has` to check against the mini app library: `name` is a regex for the mini app's name (case-insensitive), and the task passes if one mini app whose name matches satisfies all conditions.
  The goal has the user state a name containing `{run}` (`名字就叫「记账 {run}」`, "name it 'expense tracker {run}'"), and `name` uses the same (`{run}` is replaced literally with the run name): only this task's own mini app is accepted, and similar mini apps already on the phone are neither changed nor written into.
  `created: true` requires that it was newly created in this task (an existing mini app of the same name on the phone does not count); `minRows` is the minimum number of rows written since this task started (summed over all tables); `text` must appear in some cell of those rows.
  With `notice` (`app` is the package name that posts the notification, `text` the notification text), the evaluator first turns on this mini app's notification data source for the user and binds it to `app`, passes the notification directly to notification dispatch (bypassing the system notification shade), waits for it to be written, then checks, and turns the data source back off afterwards; in this case `minRows` is at least 1.
  Follow-up tasks on the same mini app share the same `session` (run in one conversation in id order); the first task checks the creation, and later ones do not create it again.
  Recording tasks, besides the row count, also use `text` to check a word that only exists if the entry follows the goal, so that the Agent cannot pass just by computing the answer from the numbers in the goal.
  After the whole round has run and been scored, the evaluator deletes the mini apps created by this run (those created after the run started whose name matches a created check or contains the run name; together with their data sources, plans and shortcuts), so they do not stay in later opening context; those that cannot be deleted are listed in the summary's "留下的测试数据" (leftover test data) section.
- When a web task forces the web with `channel`, "用网页" (use the web) is added in front of the goal; if the goal already says so, it is not added again. Web tasks use the desktop version of the website by default; for tasks that download a file and then compute, only use public files with fixed content, and state in `note` how the answer was obtained.
- **Mock websites**: tasks that test operating web pages (filling in forms, filtering, calendars, pop-up sign-in, uploads, switches inside an iframe...) run on mock websites that come with the evaluation, so results are fixed and not affected by redesigns or risk controls of real websites. In this fork the mock websites, their data and these tasks' goals are Korean.
  - The pages are in `app/src/androidTest/assets/eval-site/<site>/`, one `https://<site>.mika-eval.test/` domain per site (`EvalSites`; `.test` is a reserved suffix and does not go over the network). The evaluator loads them only into the task's browser through `EvalHooks.webAssetLoaders`; the product cannot open them.
  - The pages record what the user submitted into the site's web storage through the shared `common.js` (`EvalLog.add`), and `/log.html` lists one entry per line; tasks read this page with a web_has check, each line written as "[kind] name=value; name=value" (for example "[예약] 이름=...; 휴대전화=..."; whitespace is ignored when checking).
  - Before each task starts, the web storage of these sites is cleared (`EvalSites.clearStorage`), so submissions and sign-ins from the previous task do not remain.
  - New sites are added to `EvalSites.SITES`; shared files go in `eval-site/shared/` (do not start a folder name with an underscore: packaging drops such folders as hidden), and files not found in a site are looked up there. Write tasks carry a `marker` containing `{run}` as usual, checked by a web_has check.
- `note` is written for reviewers (why the task is set up this way); the evaluator does not use it.

## How to run

First configure the main model with `LiveRunTest#configureProvider`, then:

```sh
adb -s <device> shell am instrument -w \
  -e class com.wangzan101.mika.eval.EvalRunTest \
  -e evalRun <run name> [-e evalSet <folder or id prefix, e.g. read/content>] [-e evalSplit tune|holdout] \
  [-e evalPriceIn <price per million input tokens> -e evalPriceOut <output price> -e evalPriceCached <cached price>] \
  com.wangzan101.mika.test/androidx.test.runner.AndroidJUnitRunner
```

- Without `evalSet`, the full set runs (except smoke tasks and special task sets). `-e evalSplit tune|holdout` runs only one pool; without it, both pools run (see "Tuning pool and holdout pool" above). The full set takes several hours; run it in batches by folder.
- During development Mika runs autonomously (`autonomous = true`, `confirmations = null` in `TaskRun`), so the confirmation gate does not take effect, and the evaluation's automatic rejection (`EvalHooks.decisionFor`) is not triggered either: there is no safety net. The `write` class runs as usual; the `irreversible` class does not run by default, and **do not run it now**: adding `-e evalAllowIrreversible true` really sends messages, deletes data and places orders. Tasks that did not run are recorded as skipped in the summary, with the reason.
- Other parameters: `-e evalChannel web|app` forces every task through the web or the app, to compare the two routes; `-e evalOnTakeover cancel|wait` decides whether to cancel or wait for a person on takeover (cancel by default); `-e evalFlags none|<key=on,…>` temporarily changes speed-up switches and restores them after the run; only `-e learnSkills on` and `-e memory on` let the evaluation learn skills and record memory automatically (both off by default, so scores are not affected by the previous round).
- Results are in the app's external files folder `eval/<run name>/`: `summary.md` (with a "运行小结" (run summary) section: first feedback, number of round trips, where the time went across model / screen reading / actions / other, one line per task), `scores.jsonl` (with the full answer text, each task with `metrics`), `metrics.json` (the run summary `RunMetrics` of each task), `<id>/run/` (complete run records). Pull them somewhere outside the repository to look at them; results are not committed to the repository, and when quoted in a summary, full answer text, screenshots, device serial numbers and local paths are left out.
- Data created by write tasks carries markers, is listed at the end of the summary, and is cleaned up by hand.

## How to override a judgment by hand

The evaluator only gives a preliminary judgment. After looking at the run records in `<id>/run/`, a person may override it; overrides go in the "人工改判" (manual overrides) section at the end of the summary, and each entry gives: task id, original judgment → new judgment, evidence (quoting the screen text or the final answer verbatim).

- Without evidence in the run records, no override.
- Do not change "did not pass" to "passed" unless the evidence shows the answer really is right and the check rule misjudged it (for example, the value in the answer is in the screen reading, but the way it was written was not recognized).
- Failure classes (`perception`, `route`, `barrier`, `app_state`...) are changed according to what really happened in the run records, not patched for a single task.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
