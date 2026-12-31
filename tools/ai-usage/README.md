# AI 사용 분포도 (시제품)

Claude Code 사용 기록을 프롬프트 1건 = 점 1개로 보여주는 HTML 파일 하나. `index.html`을 받아 더블클릭하면 열린다.
기록은 브라우저 안에서만 읽고 외부로 보내지 않는다(CSP로 차단).

## 알아둘 점

- 단가는 2026-12-31에 [공식 문서](https://platform.claude.com/docs/en/about-claude/pricing)에서 확인했다. 화면의 단가 표에서 바꿀 수 있다.
- 기준값은 `index.html`의 `LIMITS` 한곳에 있다. 절약액은 가정이 섞인 추정이다(정리 뒤 5만 토큰이 남음, 요약 5,000토큰 등).
- 기록 형식은 Claude Code 내부 형식이라 [버전마다 바뀔 수 있다](https://code.claude.com/docs/en/sessions). 모르는 줄은 건너뛰고 개수를 보여준다.
- 대화 압축의 요약 호출처럼 기록에 안 남는 사용량은 계산할 수 없다.
- 기록은 기본 30일 뒤 지워진다. `settings.json`의 `cleanupPeriodDays`로 늘리고, 위치는 환경 변수 `CLAUDE_CONFIG_DIR`로 바꾼다.
- API 키로 쓰면 캐시는 기본 5분만 유지된다. 5분 넘게 쉬었다 온 요청은 "그대로 이어가기"(실제 비용)와 "새 세션"(추정)을 비교해 제안한다. 새 세션은 쉬기 전에 메모를 받아 두고 5만 토큰으로 다시 시작한다고 가정하며, 20% 이상 쌀 때만 권한다.
- 비효율 "쉬었다 와서 다시 읽기"와 절약액 합계는 그대로 1시간 넘게 쉰 경우만 센다. 위 비교는 합계에 더하지 않는다.

## 테스트

```bash
node --test tools/ai-usage/test/engine.test.mjs
```

손으로 계산한 정답은 `test/expected.mjs`, 가짜 기록은 `test/fixtures.mjs`에 있다. `test/browser.mjs`(화면)와 `test/big.mjs`(300MB)는 playwright가 있어야 한다.
