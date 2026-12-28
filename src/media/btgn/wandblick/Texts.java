package media.btgn.wandblick;

import android.content.Context;

/** Translates errors. All other texts come directly from res/values/strings.xml and res/values-de/strings.xml. */
final class Texts {
    private Texts() {}

    static String error(Context c, Throwable e) {
        if (!(e instanceof Problem)) return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        Problem problem = (Problem) e;
        switch (problem.kind) {
            case TOKEN: return c.getString(R.string.error_token);
            case NO_HOME_ASSISTANT: return c.getString(R.string.error_no_home_assistant);
            case HTTP_STATUS: return c.getString(R.string.error_http_status, problem.detail);
            case TOO_LARGE: return c.getString(R.string.error_too_large);
            case LOGIN_FAILED: return c.getString(R.string.error_login_failed);
            case COMMANDS_REFUSED: return c.getString(R.string.error_commands_refused);
            case WRONG_CERTIFICATE: return c.getString(R.string.error_wrong_certificate, problem.detail);
            case NO_WEBSOCKET: return c.getString(R.string.error_no_websocket, problem.detail);
            case CLOSED: return c.getString(R.string.error_closed);
            case SENSORS_REFUSED: return c.getString(R.string.error_sensors_refused);
            case BAD_VERSION_FILE: return c.getString(R.string.error_bad_version_file);
            case BAD_CHECKSUM: return c.getString(R.string.error_bad_checksum);
            default: return c.getString(R.string.error_bad_answer);
        }
    }
}
