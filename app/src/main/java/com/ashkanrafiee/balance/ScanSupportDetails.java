package com.ashkanrafiee.balance;

import android.content.Context;
import android.content.SharedPreferences;

import com.ashkanrafiee.balance.BalanceData.ScanOutcome;
import com.ashkanrafiee.balance.BalanceData.ScanOutcome.Status;

import java.util.Map;
import java.util.regex.Pattern;

/** Keeps only the latest result of each scan pass and the most recent failure for support. */
final class ScanSupportDetails {
    private static final String PREFS = "scan_support_details";
    private static final String LAST_FAILURE = "last_failure";
    private static final int MAX_RECORD_LENGTH = 512;
    private static final Pattern VERSION = Pattern.compile("[0-9]{1,4}(\\.[0-9]{1,4}){0,3}");

    enum Pass {
        BALANCE("Balance"), HISTORY("History");

        final String label;

        Pass(String label) { this.label = label; }
    }

    enum Stage {
        PREPARING, READING_INBOX, READING_DATA, PROCESSING_MESSAGES, RECONCILING, VERIFYING_SOURCE,
        WRITING_DATA, TEMPORARY_STORAGE
    }

    private enum Mode { UNKNOWN, FULL, INCREMENTAL }

    private ScanSupportDetails() { }

    static final class Attempt {
        private final Context context;
        private final Pass pass;
        private Mode mode = Mode.UNKNOWN;
        private Stage stage = Stage.PREPARING;

        Attempt(Context context, Pass pass) {
            this.context = context;
            this.pass = pass;
        }

        void mode(boolean full) { mode = full ? Mode.FULL : Mode.INCREMENTAL; }

        void stage(Stage stage) { this.stage = stage; }

        Status failureStatus() {
            return switch (stage) {
                case READING_INBOX, PROCESSING_MESSAGES, RECONCILING -> Status.PROVIDER_ERROR;
                case VERIFYING_SOURCE -> Status.SOURCE_ERROR;
                default -> Status.SAVE_ERROR;
            };
        }

        ScanOutcome finish(ScanOutcome outcome) {
            try {
                Status status = outcome.status;
                Stage recordedStage = switch (status) {
                    case SOURCE_ERROR -> Stage.VERIFYING_SOURCE;
                    case SCRATCH_ERROR -> Stage.TEMPORARY_STORAGE;
                    default -> stage;
                };
                String record = pass.name() + ',' + status.name() + ',' + mode.name()
                    + ',' + recordedStage.name();
                if (isFailure(status)) record += ScanFailure.snapshot(context);
                SharedPreferences.Editor editor = preferences(context).edit()
                    .putString(pass.name(), record);
                if (isFailure(status)) {
                    // Scan workers can exit immediately after an error. Flush both records
                    // together so a process stop doesn't erase the only failure evidence.
                    editor.putString(LAST_FAILURE, record).commit();
                } else {
                    editor.apply();
                }
            } catch (RuntimeException ignored) {
                // Support details must never change the scan outcome.
            }
            return outcome;
        }
    }

    static String report(Context context) {
        String results = savedResults(context);
        if (results == null) return null;
        return "Balance scan details"
            + "\nApp version: " + version(ScanDiagnostics.appVersion(context))
            + "\n" + ScanDiagnostics.deviceLine() + "\n" + results;
    }

    /** A snapshot of the latest results and last failure, without repeating version metadata. */
    static String savedResults(Context context) {
        if (context == null) return null;
        try {
            Map<String, ?> records = preferences(context).getAll();
            StringBuilder results = new StringBuilder();
            for (Pass pass : Pass.values()) {
                Result latest = Result.parse(records.get(pass.name()));
                if (latest != null && latest.pass == pass) {
                    if (results.length() > 0) results.append('\n');
                    results.append("Latest ").append(pass.label).append(": ");
                    latest.appendTo(results);
                }
            }
            String failure = formatFailure(records.get(LAST_FAILURE));
            if (failure != null) {
                if (results.length() > 0) results.append('\n');
                results.append(failure);
            }
            return results.length() == 0 ? null : results.toString();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String formatFailure(Object record) {
        Result failure = Result.parse(record);
        if (failure == null || !isFailure(failure.status)) return null;
        StringBuilder out = new StringBuilder("Last failure (")
            .append(failure.pass.label).append("): ");
        failure.appendTo(out);
        return out.toString();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static boolean isFailure(Status status) {
        return status != Status.SUCCESS && status != Status.BUSY;
    }

    private static String version(String value) {
        return value != null && value.length() <= 19 && VERSION.matcher(value).matches()
            ? value : "unknown";
    }

    private static final class Result {
        final Pass pass;
        final Status status;
        final Mode mode;
        final Stage stage;
        final String detail;

        Result(Pass pass, Status status, Mode mode, Stage stage, String detail) {
            this.pass = pass;
            this.status = status;
            this.mode = mode;
            this.stage = stage;
            this.detail = detail;
        }

        static Result parse(Object value) {
            if (!(value instanceof String record) || record.length() > MAX_RECORD_LENGTH) return null;
            String[] fields = record.split(",", -1);
            String detail = ScanFailure.describe(fields);
            if (detail == null) return null;
            try {
                return new Result(Pass.valueOf(fields[0]), Status.valueOf(fields[1]),
                    Mode.valueOf(fields[2]), Stage.valueOf(fields[3]), detail);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }

        void appendTo(StringBuilder out) {
            if (isFailure(status)) {
                out.append("error_category=").append(status.name())
                    .append(", failed_stage=").append(stage.name());
            } else {
                out.append("result=").append(status.name());
            }
            out.append(", mode=").append(mode.name());
            if (isFailure(status)) out.append(detail);
        }
    }
}
