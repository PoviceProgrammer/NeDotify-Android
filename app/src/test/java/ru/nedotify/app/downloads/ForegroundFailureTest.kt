package ru.nedotify.app.downloads

import org.junit.Assert.*
import org.junit.Test

class ForegroundFailureTest {
    @Test fun platformRestrictionKeepsOrdinaryWorkManagerJobBudget()=kotlinx.coroutines.test.runTest {
        assertFalse(tryDownloadForeground {throw IllegalStateException("wrapped",ForegroundServiceStartNotAllowedException())})
        assertTrue(tryDownloadForeground {})
        try {tryDownloadForeground {throw IllegalArgumentException("broken")};fail("unrelated errors propagate")}
        catch(_:IllegalArgumentException){}
    }
    private class ForegroundServiceStartNotAllowedException:RuntimeException()
    @Test fun wrappedPlatformRestrictionHasActionableMessageAndNoRetry() {
        val error=IllegalStateException("worker failed",ForegroundServiceStartNotAllowedException())
        assertTrue(foregroundStartRestricted(error))
        assertTrue(failureText(error,null).contains("Android"))
        assertTrue(failureText(error,null).contains("Откройте приложение"))
        assertFalse(downloadRetry(error,0,null))
    }
    @Test fun unrelatedWorkerFailureIsNotForegroundQuota() {
        assertFalse(foregroundStartRestricted(IllegalStateException("bad package")))
    }
}
