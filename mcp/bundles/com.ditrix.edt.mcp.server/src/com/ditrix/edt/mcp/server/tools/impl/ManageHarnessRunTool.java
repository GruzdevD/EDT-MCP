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
            .stringProperty("branch","Full checked-out branch.",true)
            .enumProperty("operation","Operation.",true,"start","save","bind","read","finish","discoverClosed")
            .stringProperty("ownerKey","Private runtime key, 32 random bytes in lowercase hex.",true)
            .stringProperty("runId","Canonical UUID. Omit on discovery.").stringProperty("changeId","Bind with state.md after research.")
            .stringProperty("file","Typed .autopilot document.").stringProperty("expectedRevision","Decimal run revision or absent.")
            .stringProperty("operationId","Canonical UUID for a mutation or exact receipt lookup.")
            .stringProperty("generation","Opaque UUID set on start and required on mutations to that generation.")
            .stringProperty("base64","Exact document contents.").build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Request processed.",true).stringProperty("status","Run status.")
            .stringProperty("runId","Bound run UUID.").integerProperty("revision","Current revision.").objectProperty("documents","Document digests.")
            .stringProperty("changeId","Bound change.").stringProperty("base64","Requested document.")
            .stringProperty("digest","SHA-256 of the requested bytes.").stringProperty("generation","Checkpoint generation.")
            .stringProperty("operationId","Operation receipt UUID.").stringProperty("resultId","Stable closed result address.")
            .stringProperty("retainUntil","UTC deadline for reading a closed run.")
            .stringProperty("reason","Addressed migration reason, if applicable.").build();
    }
    @Override public String execute(Map<String,String> params)
    {
        String missing = JsonUtils.requireArguments(params,"repoId","projectName","branch","operation","ownerKey");
        if (missing != null) { return missing; }
        try
        {
            var q = new HarnessRun.Request(JsonUtils.extractStringArgument(params, "operation"),
                JsonUtils.extractStringArgument(params, "runId"), JsonUtils.extractStringArgument(params, "changeId"),
                JsonUtils.extractStringArgument(params, "file"), JsonUtils.extractStringArgument(params, "expectedRevision"),
                JsonUtils.extractStringArgument(params, "operationId"), JsonUtils.extractStringArgument(params, "base64"),
                JsonUtils.extractStringArgument(params, "generation"));
            return HarnessRun.execute(JsonUtils.extractStringArgument(params, "repoId"),
                JsonUtils.extractStringArgument(params, "projectName"), JsonUtils.extractStringArgument(params, "branch"),
                JsonUtils.extractStringArgument(params, "ownerKey"), q).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Invalid run or unavailable checkpoint.").toJson(); }
    }
}
