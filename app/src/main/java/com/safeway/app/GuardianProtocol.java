package com.safeway.app;

/** Time and delivery rules shared by the home screen, monitor and retry worker. */
final class GuardianProtocol {
    static final long TTL = 15 * 60_000L;
    private static final long[] BACKOFF = {5_000, 15_000, 45_000};

    private GuardianProtocol() {}

    static long retryDelay(int failures) {
        return failures >= 1 && failures <= BACKOFF.length ? BACKOFF[failures - 1] : -1;
    }

    static boolean transientFailure(int code) {
        return code == 0 || code == 408 || code == 429 || code >= 500;
    }

    static boolean overdue(boolean active, long deadline, long now) {
        return active && deadline > 0 && now >= deadline;
    }

    static long elapsedMinutes(long startedAt, long now) {
        return startedAt > 0 ? Math.max(0, (now - startedAt) / 60_000L) : 0;
    }

    static String eventName(String type) {
        switch (type) {
            case "RETURN_STARTED": return "귀가 시작";
            case "RETURN_COMPLETED": return "귀가 완료";
            case "AI_DANGER": return "위험 감지";
            case "ROUTE_DEVIATION": return "경로 이탈";
            case "RETURN_OVERDUE": return "도착 예정 시간 초과";
            default: return "보호자";
        }
    }

    static String deliveryText(String state, long confirmedAt) {
        if (confirmedAt > 0) return "보호자 확인 완료";
        switch (state) {
            case "local": return "보호자 미연결 · 이 기기에서만 기록합니다";
            case "setup": return "서버 주소를 설정해주세요";
            case "link": return "보호자를 다시 연결해주세요";
            case "changed": return "연결이 변경되어 이번 귀가의 공유를 중단했습니다";
            case "sending": return "서버에 전송 중";
            case "waiting": return "서버 연결 실패 · 자동 재시도 대기";
            case "pending": return "서버 접수 · 발송 대기";
            case "retrying": return "서버 접수 · 알림 재시도 중";
            case "accepted": return "푸시 발송 요청 접수 · 보호자 미확인";
            case "failed": return "서버 접수 · 푸시 발송 실패";
            case "offline": return "서버 접수 미확인 · 다시 보내주세요";
            case "expired": return "재시도 기한 만료 · 직접 연락해주세요";
            case "stale": return "이전 알림 요청이 종료되었습니다";
            default: return "발송 결과 미확인";
        }
    }
}
