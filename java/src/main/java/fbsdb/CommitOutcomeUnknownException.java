package fbsdb;

import java.sql.SQLRecoverableException;

// The connection failed during the automatic Commit after a statement: Oracle may or may not have saved it.
final class CommitOutcomeUnknownException extends SQLRecoverableException {
    CommitOutcomeUnknownException(java.sql.SQLException cause) {
        super("The connection failed while committing this statement. Oracle may or may not have saved it: "+cause.getMessage(),cause.getSQLState(),cause.getErrorCode(),cause);
    }
}
