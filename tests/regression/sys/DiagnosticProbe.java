package com.local.colorpip.ui;
import android.os.Bundle;
import com.local.colorpip.core.PipConstants;
import com.local.colorpip.core.ProcessProbe;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class DiagnosticProbe {
    @Test public void readiness()throws Exception{
        Bundle reply=new Bundle();
        reply.putBoolean("alive",true);reply.putBoolean("prefs_readable",true);
        reply.putString("version_name",PipConstants.MODULE_VERSION_NAME); reply.putInt("version_code",PipConstants.MODULE_VERSION_CODE);
        reply.putBoolean("shell_supported",true);
        reply.putString("shell_runtime","");
        assertEquals(SystemUiStatus.UNKNOWN, SystemUiStatus.from(true,reply));
        reply.putString("shell_runtime", "PiP2");
        reply.putBoolean("menu_attached",false);
        assertEquals(SystemUiStatus.UNSUPPORTED, SystemUiStatus.from(true,reply));
        reply.putBoolean("menu_attached",true);
        assertEquals(SystemUiStatus.READY, SystemUiStatus.from(true,reply));
        DiagnosticsActivity.DiagReport report=new DiagnosticsActivity.DiagReport();
        report.sysServerLiveProbe=true;
        report.processes.put("android",new ProcessProbe.Reply(ProcessProbe.State.REPLIED,PipConstants.MODULE_VERSION_NAME,PipConstants.MODULE_VERSION_CODE,false));
        DiagnosticEvidence evidence=new DiagnosticEvidence(RuntimeEnvironment.getApplication(),report);
        assertFalse(evidence.frameworkReady);
        assertTrue(evidence.frameworkUnavailable && evidence.readinessUnknown);
        assertTrue(report.feedback().contains("Framework NOT_READY"));
    }
}
