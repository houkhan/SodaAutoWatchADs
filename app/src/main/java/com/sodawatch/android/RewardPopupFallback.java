package com.sodawatch.android;

import com.sodawatch.android.AdFlow.Phase;
import com.sodawatch.android.AdFlow.Signal;

final class RewardPopupFallback {
    static final long POPUP_WAIT_TIMEOUT = 15_000L;
    static final long COMPLETE_RETRY_DELAY = 5_000L;
    static final int COMPLETE_MAX_BACK_ATTEMPTS = 3;

    enum Outcome { NONE, SEND_BACK, ABORT }
    record Result(Outcome outcome, boolean startedWaiting, boolean startedComplete,
                  boolean endedWaiting, boolean endedAfterBack, boolean completeRetry,
                  int backAttempt) {
        private static final Result NONE = new Result(Outcome.NONE, false, false, false, false, false, 0);
    }
    private enum Mode { NONE, POPUP, COMPLETE }

    private Mode mode = Mode.NONE;
    private long stageStartedAt;
    private int backAttempts;
    private boolean playbackSeen;

    boolean active() { return mode != Mode.NONE; }

    String describe(long now) {
        if (mode == Mode.NONE) return "当前未在兜底等待";
        long elapsedSeconds = Math.max(0, now - stageStartedAt) / 1_000L;
        if (mode == Mode.COMPLETE) {
            long limitSeconds = COMPLETE_RETRY_DELAY / 1_000L;
            String state = backAttempts == 0
                    ? "已点击「领取成功」，等待奖励弹窗"
                    : "已发送返回键 " + backAttempts + "/" + COMPLETE_MAX_BACK_ATTEMPTS + " 次，继续等待奖励弹窗";
            return state + "（已等待 " + elapsedSeconds + " 秒，最多 " + limitSeconds + " 秒）";
        }
        long limitSeconds = POPUP_WAIT_TIMEOUT / 1_000L;
        String state = backAttempts == 0 ? "等待奖励弹窗" : "已发送返回键，等待奖励弹窗";
        return state + "（已等待 " + elapsedSeconds + " 秒，最多 " + limitSeconds + " 秒）";
    }

    Result observe(long now, Phase phase, Signal signal) {
        if (mode == Mode.COMPLETE) return observeComplete(now, phase, signal);
        if ((phase == Phase.WATCHING || phase == Phase.WAITING_FOR_RETURN) && signal == Signal.COMPLETE) {
            return startComplete(now);
        }
        return switch (phase) {
            case READY, WAITING_FOR_AD -> {
                playbackSeen = false;
                yield endWait();
            }
            case WATCHING -> observeWatching(now, signal);
            case WAITING_FOR_RETURN -> observeReturning(now, signal);
        };
    }

    private Result observeComplete(long now, Phase phase, Signal signal) {
        if (phase == Phase.READY || phase == Phase.WAITING_FOR_AD) return endWait();
        if (signal == Signal.COMPLETE || signal == Signal.UNKNOWN) return advanceComplete(now);
        return endWait();
    }

    private Result observeWatching(long now, Signal signal) {
        if (signal == Signal.TIMER || signal == Signal.LIVE_CANCEL
                || signal == Signal.RESUME || signal == Signal.TOP_CONTINUE) {
            playbackSeen = true;
            return endWait();
        }
        if (signal == Signal.BLOCKED) return endWait();
        if (signal == Signal.UNKNOWN || signal == Signal.ENTRY) {
            return playbackSeen ? awaitPopup(now) : endWait();
        }
        if (signal == Signal.DOWNLOAD_PROMO) {
            // Closing the promo popup may return to a screen that still needs the reward popup.
            return endWait();
        }
        playbackSeen = false;
        return endWait();
    }

    private Result observeReturning(long now, Signal signal) {
        playbackSeen = false;
        if (signal == Signal.BLOCKED) return endWait();
        if (signal == Signal.UNKNOWN) return awaitPopup(now);
        return endWait();
    }

    private Result startComplete(long now) {
        mode = Mode.COMPLETE;
        backAttempts = 0;
        playbackSeen = false;
        stageStartedAt = now;
        return new Result(Outcome.NONE, true, true, false, false, true, 0);
    }

    private Result advanceComplete(long now) {
        if (now - stageStartedAt < COMPLETE_RETRY_DELAY) return Result.NONE;
        stageStartedAt = now;
        if (backAttempts < COMPLETE_MAX_BACK_ATTEMPTS) {
            backAttempts++;
            return new Result(Outcome.SEND_BACK, false, false, false, false, true, backAttempts);
        }
        int attempts = backAttempts;
        mode = Mode.NONE;
        backAttempts = 0;
        return new Result(Outcome.ABORT, false, false, false, attempts > 0, true, attempts);
    }

    private Result awaitPopup(long now) {
        if (mode == Mode.NONE) {
            mode = Mode.POPUP;
            backAttempts = 0;
            stageStartedAt = now;
            return new Result(Outcome.NONE, true, false, false, false, false, 0);
        }
        if (mode != Mode.POPUP) return Result.NONE;
        long elapsed = now - stageStartedAt;
        if (backAttempts == 0) {
            if (elapsed >= POPUP_WAIT_TIMEOUT) {
                backAttempts = 1;
                stageStartedAt = now;
                return new Result(Outcome.SEND_BACK, false, false, false, false, false, 1);
            }
        } else if (elapsed >= POPUP_WAIT_TIMEOUT) {
            int attempts = backAttempts;
            mode = Mode.NONE;
            backAttempts = 0;
            return new Result(Outcome.ABORT, false, false, false, true, false, attempts);
        }
        return Result.NONE;
    }

    private Result endWait() {
        if (mode == Mode.NONE) return Result.NONE;
        Mode previous = mode;
        int attempts = backAttempts;
        mode = Mode.NONE;
        backAttempts = 0;
        return new Result(Outcome.NONE, false, false, true, attempts > 0,
                previous == Mode.COMPLETE, attempts);
    }
}
