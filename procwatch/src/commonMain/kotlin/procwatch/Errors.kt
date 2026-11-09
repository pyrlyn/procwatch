package procwatch

/** Base class of all exceptions thrown by procwatch. */
public open class ProcWatchException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * The process does not exist: it was never started, has already exited, or is a zombie
 * waiting to be reaped.
 *
 * @property pid the requested process id.
 */
public class ProcessNotFoundException(public val pid: Int) :
    ProcWatchException("Process $pid does not exist or has exited")

/**
 * The OS refused to reveal information about the process. On macOS this happens for processes
 * of other users unless the monitor runs as root; on Linux for hardened `/proc` mounts
 * (`hidepid`). Fields that are merely restricted (for example disk I/O of another user's
 * process on Linux) do not raise this exception — they are reported as `null`.
 *
 * @property pid the requested process id.
 */
public class ProcessAccessDeniedException(public val pid: Int, detail: String) :
    ProcWatchException("Access to process $pid denied ($detail). Run as the same user or as root.")
