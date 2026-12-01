package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.HarnessRun;

public final class ManageHarnessRunTool implements IMcpTool
{
    public static final String NAME = "manage_harness_run";
    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription() { return "Discover, start or checkpoint a remote autonomous harness run."; }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object().stringProperty("repoId","Repository alias.",true).stringProperty("projectName","EDT project.",true)
            .stringProperty("branch","Full checked-out branch.",true).enumProperty("operation","Operation.",true,"start","save","read","finish")
            .stringProperty("ownerKey","Private runtime key, 32 random bytes in lowercase hex.",true)
            .stringProperty("runId","Canonical UUID. Omit on discovery.").stringProperty("changeId","Bind with state.md after research.")
            .stringProperty("file","Typed .autopilot document.").stringProperty("expectedRevision","Decimal run revision or absent.")
            .stringProperty("operationId","Canonical UUID for write retries.").stringProperty("base64","Exact document contents.").build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Request processed.",true).stringProperty("status","Run status.")
            .stringProperty("runId","Bound run UUID.").integerProperty("revision","Current revision.").objectProperty("documents","Document digests.")
            .stringProperty("changeId","Bound change.").stringProperty("base64","Requested document.").build();
    }
    @Override public String execute(Map<String,String> p)
    {
        String missing = JsonUtils.requireArguments(p,"repoId","projectName","branch","operation","ownerKey");
        if (missing != null) { return missing; }
        try
        {
            var q = new HarnessRun.Request(arg(p,"operation"),arg(p,"runId"),arg(p,"changeId"),arg(p,"file"),
                arg(p,"expectedRevision"),arg(p,"operationId"),arg(p,"base64"));
            return HarnessRun.execute(arg(p,"repoId"),arg(p,"projectName"),arg(p,"branch"),arg(p,"ownerKey"),q).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Invalid run or unavailable checkpoint.").toJson(); }
    }
    private static String arg(Map<String,String> p,String k) { return JsonUtils.extractStringArgument(p,k); }
}
