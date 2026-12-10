# 중국어 → 영어 번역 동기화 도구

이 포크는 원본(wangzan101/Mika)의 중국어 개발 문서와 코드 주석을 영어로 옮겼다(`docs/ko-fork/CHANGES.md`의 "중국어 문서·주석 영어 전환"). 원본은 앞으로도 중국어로 쓴다. 영어로 바뀐 파일에 원본을 그대로 합치면, 원본이 고친 문서와 주석마다 충돌이 난다.

이 폴더의 도구는 번역을 기억해 둔다. 원본을 합치기 전에 번역을 중국어로 되돌리고, 합친 뒤 다시 영어로 바꾼다. 그러면 충돌은 포크의 실제 변경(한국어 현지화)과 원본 변경이 겹친 곳에서만 나고, 새로 들어온 중국어만 번역하면 된다.

## 들어 있는 것

| 파일 | 하는 일 |
|---|---|
| `cmt.py` | Kotlin·Java·AIDL·C 주석. 렉서(`ktlex.py`)로 주석만 잘라 번역을 넣고 빼며, 코드는 한 글자도 바꾸지 않는다. |
| `lines.py` | 문서와 그 밖의 파일(스크립트, XML, YAML, 웹 자산). 번역문의 N번째 줄이 원문 N번째 줄의 번역이다. |
| `doc.py` | 번역할 줄이 있는 문서를 조각으로 나눠 번역자에게 맡기고, 구조를 검사해 다시 조립한다. |
| `othercheck.py` | Kotlin 밖의 코드 파일에서 주석만 바뀌었는지 검사한다(파이썬 토큰, JS 토큰, XML, 셸). |
| `addnotice.py` | 고친 원본 파일에 포크 수정 표시를 넣는다(Apache-2.0 4(b)). |
| `apply_review.py` | 독립 검수 결과를 번역 결과물에 반영한다. |
| `uistrings.py` | 앱 화면 문구의 중국어·영어 대응표를 만든다. 번역자가 화면 문구의 영어 표기를 찾을 때 쓴다. |
| `linkcheck.py` | 추적되는 md 파일의 상대 링크가 있는 파일을 가리키는지 본다. |
| `glossary.tsv` | 용어집(중국어, 영어, 메모). |
| `briefs/` | 번역·검수 에이전트에게 줄 지시문. `<repo>`와 `<work>`를 실제 경로로 바꿔서 준다. |
| `memory/` | 번역 메모리. `record`가 만든다. 손으로 고치지 않는다. |
| `test_en_sync.py` | 작은 임시 저장소로 기록·되돌리기·적용·원본 변경을 시험한다. |

메모리 파일은 다음과 같다.

- `memory/comments.jsonl`: 주석 단위(블록 주석 하나, 이어진 `//` 줄들, 줄 끝 주석 하나)의 중국어와 영어.
- `memory/comment-ambiguous.jsonl`: 서로 다른 중국어 주석이 같은 영어가 된 곳. 파일마다 파일 안 순서대로 적혀 있고, 되돌릴 때 이 목록을 먼저 본다.
- `memory/comment-alternates.jsonl`: 나중에 고친 번역의 예전 영어. 번역을 고치기 전에는 없다.
- `memory/lines.jsonl`: 파일별 줄 단위 번역. 일부러 중국어로 둔 줄의 해시(`keep`)도 있다. 영어판에서 줄 수가 달라진 파일(중국어·영어 병기였던 이슈 양식 등)은 통째로 기억한다(`whole`).

## 원본 동기화 절차

작업 트리가 깨끗한 상태에서 포크 브랜치(`korea-localization`)에서 시작한다. 아래 명령은 같은 셸에서 이어서 친다.

1. 임시 브랜치에서 번역을 되돌린다.

   ```sh
   E=tools/ko-fork/en-sync
   git fetch upstream
   git switch -c en-sync/tmp
   python3 $E/cmt.py restore && python3 $E/lines.py restore
   git add -A && git commit -m "tmp: 번역을 중국어로 되돌림"
   ```

   `restore`가 "translated lines not found"나 "ambiguous units left in English"를 출력하면, 기록하지 않고 손으로 고친 번역이 있다는 뜻이다(아래 "번역을 손으로 고칠 때"). 주석은 알리지 않고 넘어간다. 그 자리는 영어로 남고, 원본이 같은 주석이나 줄을 고쳤다면 충돌한다.

2. 원본을 합친다.

   ```sh
   git merge upstream/main
   # 충돌을 풀고 git commit
   M0=$(git rev-parse HEAD)
   ```

   - 영어판이 있어서 지운 중국어 문서(`docs/faq.md` 등)를 원본이 고쳤으면 DU 충돌이 난다. 원본이 영어판(`*.en.md`)도 같이 고쳤는지 보고 `git rm`으로 지운 채 둔다.
   - 나머지 충돌은 평소처럼 푼다. 이 충돌은 번역과 상관없는 포크 자체의 변경에서 난다.
   - 합친 커밋 `M0`은 전부 중국어다.

3. 아는 번역을 다시 넣는다.

   ```sh
   python3 $E/cmt.py apply && python3 $E/lines.py apply
   python3 $E/cmt.py verify $M0
   git add -A && git commit -m "tmp: 아는 번역을 다시 넣음"
   KNOWN=$(git rev-parse HEAD)
   ```

   `verify`는 주석 밖이 `M0`과 같은지 본다.

4. 새로 들어온 중국어를 옮긴다. 무엇이 남았는지는 아래 명령으로 본다.

   ```sh
   python3 $E/cmt.py stats; python3 $E/lines.py stats; python3 $E/doc.py list
   ```

   - 주석: `cmt.py extract <work>/cmt`로 묶음을 만들고 `briefs/comments.md`를 준다. 번역이 끝나면 `cmt.py status <work>/cmt`, `cmt.py merge <work>/cmt`, `cmt.py apply` 순서로 넣는다.
   - 문서: `doc.py split <work>/docs`로 조각을 만들고 `briefs/docs.md`를 준다. 번역이 끝나면 `doc.py status <work>/docs`로 확인하고 `doc.py assemble <work>/docs`로 넣는다.
   - 그 밖의 파일: `lines.py stats`가 알려 준 줄을 `briefs/other-code.md`대로 직접 고치고 `othercheck.py`로 확인한다.
   - 지시문이 쓰는 화면 문구표는 `python3 $E/uistrings.py > <work>/ui-strings.tsv`로 만든다.
   - 독립 검수를 하려면 `briefs/review-comments.md`, `briefs/review-docs.md`를 번역하지 않은 에이전트에게 주고, 결과를 `apply_review.py`로 반영한다.
   - `lines.py stats`가 `TWIN`이라고 알린 중국어 문서는 영어판이 있으니 지운다. `outside DOC_PATTERNS`라고 알린 문서는 `lines.py`의 `DOC_PATTERNS`에 넣고 `doc.py`로 옮기거나 직접 옮긴다.
   - 일부러 중국어로 두는 줄(앱이 이름으로 맞춰 보는 문구 등)은 `lines.py accept <파일>`로 남긴다.
   - 생성기가 만드는 파일의 주석을 옮겼으면 생성기 템플릿도 같이 옮긴다.

5. 새로 고친 파일에 수정 표시를 넣고, 메모리를 갱신하고, 확인한다.

   ```sh
   python3 $E/addnotice.py --changed
   python3 $E/cmt.py verify $M0
   python3 $E/cmt.py record $M0 && python3 $E/lines.py record $M0
   python3 $E/cmt.py stats; python3 $E/lines.py stats    # 둘 다 0이어야 한다
   tools/check.sh core cli app                             # CI와 같은 확인
   git add -A && git commit -m "tmp: 새 번역"
   NEWTR=$(git rev-parse HEAD)
   ```

   `record`는 `M0`(중국어)과 지금(영어)을 짝지어 메모리를 다시 쓴다.

6. 포크 브랜치에 깔끔한 기록으로 옮긴다. 임시 커밋 넷 대신, 원본을 합친 커밋 하나(아는 번역 포함)와 새 번역 커밋 하나를 만든다.

   ```sh
   MERGE=$(git commit-tree "$KNOWN^{tree}" -p korea-localization -p upstream/main -m "Merge upstream/main")
   NEW=$(git commit-tree "$NEWTR^{tree}" -p "$MERGE" -m "docs(ko): 원본에서 새로 들어온 중국어 문서·주석을 영어로")
   git switch korea-localization && git merge --ff-only "$NEW"
   git branch -D en-sync/tmp
   ```

   합친 커밋의 첫 부모 대비 변경은 원본의 변경(아는 번역은 영어로)과 충돌 해결이다.

## 번역을 손으로 고칠 때

영어로 옮긴 주석이나 문서 줄을 직접 고쳤으면, 커밋하기 전에 그 파일의 기록도 고친다.

```sh
python3 tools/ko-fork/en-sync/cmt.py record HEAD <파일>     # 주석
python3 tools/ko-fork/en-sync/lines.py record HEAD <파일>   # 문서와 그 밖의 파일
```

`record`는 HEAD의 영어를 메모리로 중국어로 되돌린 뒤 지금 파일과 짝짓는다. 주석은 주석 밖의 코드가 HEAD와 같아야 짝지을 수 있다.

기록하지 않으면 다음 동기화 때 그 자리를 되돌리지 못하고 영어로 남는다. 원본이 그 자리를 고치지 않았으면 문제없다. 고쳤으면 충돌하므로, 원본의 새 중국어를 받아 다시 옮긴다.

메모리는 같은 중국어에 번역 하나만 둔다. 같은 주석이 다른 파일에도 있으면, 다음 `apply` 때 그 파일들도 새 번역을 받는다. 고치기 전 번역은 `memory/comment-alternates.jsonl`에 남아서, 그 번역을 아직 가진 파일도 되돌릴 수 있다.

포크가 기능을 바꾸면서 새로 쓴 주석은 번역이 아니라 포크의 글이다. 기록하지 않는다.

## 확인한 것(2026-12-11)

- 왕복: 저장소 전체를 `restore`하면 번역 전 커밋(`5e0f68158`)과 2,888개 파일이 같다(수정 표시 줄 제외). 다시 `apply`하면 `restore` 전과 한 글자도 다르지 않다.
- 예행연습: 원본의 새 커밋 32개(`7fdc48d43`까지)를 임시 작업 트리에서 합쳐 봤다.
  - 영어 상태에서 바로 합치면 54개 파일이 충돌했다. `restore`한 뒤 합치면 3개였다. 영어판이 있어서 지운 중국어 문서 2개와, 포크와 원본이 같은 자리에 테스트를 더한 파일 1개다.
  - 아는 번역을 다시 넣은 뒤 남은 것은 주석 316단위(한자 약 1만 3천 자, 102개 파일), 문서 17줄, 그 밖의 파일 약 10줄이었다.
  - 6단계 명령으로 만든 합친 커밋은 첫 부모 대비 295개 파일이 바뀌었다. 원본이 바꾼 297개에서 지운 중국어 문서 2개를 뺀 수다.

## 한계

- 주석 단위의 한 줄이라도 원본이 고치면 그 단위 전체가 새 번역 대상이다.
- `lines.py stats`는 코드 파일에서 `#`, `//`, `/*`, `*`, `<!--` 주석만 본다. 파이썬 독스트링의 중국어는 따로 봐야 한다.
- `lines.py`의 `IGNORE`에 있는 곳(모델이 읽는 지시문·지식·스킬, 화면 시안, 플러그인 스킬)은 새 파일이 생겨도 알리지 않는다. 그곳의 중국어는 앱의 동작이라 옮기지 않는다.
- 생성기가 만드는 파일은 생성기 템플릿도 같이 옮겨야 한다. 지금은 `tools/brand/build_icons.py`와 `tools/sandbox/build-runtime.py`가 그렇다. 새 생성기가 생기면 확인한다.
- JS 토큰 비교(`othercheck.py`)에는 `node`와 `typescript` 모듈이 필요하다. `NODE_PATH`로 모듈 위치를 알려 준다.
