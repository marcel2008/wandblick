package media.btgn.wandblick;

import java.io.IOException;

/** An error that the classes without Android access can report; Texts turns it into a translated message. */
public class Problem extends IOException {
    public enum Kind {
        TOKEN, NO_HOME_ASSISTANT, HTTP_STATUS, BAD_ANSWER, TOO_LARGE, LOGIN_FAILED, COMMANDS_REFUSED,
        WRONG_CERTIFICATE, NO_WEBSOCKET, CLOSED, SENSORS_REFUSED, BAD_VERSION_FILE, BAD_CHECKSUM
    }

    public final Kind kind;
    public final String detail;

    public Problem(Kind kind) {
        this(kind, "");
    }

    public Problem(Kind kind, String detail) {
        super(detail.isEmpty() ? kind.name() : kind + ": " + detail);
        this.kind = kind;
        this.detail = detail;
    }
}
