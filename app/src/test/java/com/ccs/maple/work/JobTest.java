package com.ccs.maple.work;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;

public class JobTest {
    private final Job job = new Job(1, "copy", "vm", "done");

    @Test
    public void success() {
        job.finish(null);
        assertEquals(Job.State.DONE, job.state());
    }

    /** A cancel that comes too late does not turn a finished copy into a cancelled one. */
    @Test
    public void lateCancelKeepsSuccess() {
        job.cancel(null);
        job.finish(null);
        assertEquals(Job.State.DONE, job.state());
    }

    @Test
    public void failureHasAReason() {
        job.finish(new IOException("disk full"));
        assertEquals(Job.State.FAILED, job.state());
        assertEquals("disk full", job.error());
        Job other = new Job(2, "copy", null, "done");
        other.finish(new IllegalStateException());
        assertTrue(other.error().contains("IllegalStateException"));
    }

    @Test
    public void cancelledByTheUserIsNotAnError() {
        job.cancel(null);
        assertTrue(job.cancelled());
        job.finish(new IOException("cancelled"));
        assertEquals(Job.State.CANCELLED, job.state());
        assertNull(job.error());
    }

    @Test
    public void givingUpByItselfIsAnError() {
        job.cancel("time is up");
        job.finish(new IOException("cancelled"));
        assertEquals(Job.State.FAILED, job.state());
        assertEquals("time is up", job.error());
    }
}
