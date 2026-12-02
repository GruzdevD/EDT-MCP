package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.OpenSpecIntent;

/** Scoped discovery and recovery of a pre-created OpenSpec intent. */
public final class ManageOpenSpecIntentTool implements IMcpTool
{
    public static final String NAME = "manage_openspec_intent";

    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription()
    {
        return "Store or discover an OpenSpec create intent, and apply its original create UUID.";
    }

    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object().stringProperty("repoId", "Authorized repository alias.", true)
            .stringProperty("projectName", "EDT project for the worktree.", true)
            .stringProperty("branch", "Checked-out authorized ref.", true)
            .enumProperty("operation", "Intent operation.", true, "digest", "save", "read", "create", "complete")
            .stringProperty("changeId", "Chosen change name.")
            .stringProperty("operationId", "Canonical original create UUID. Omit for discovery.")
            .stringProperty("requestDigest", "Canonical digest returned by digest.")
            .stringProperty("runId", "Active owner run for a create saved in its checkpoint.")
            .stringProperty("ownerKey", "Original owner key for that run.").build();
    }

    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success", "Request processed.", true)
            .stringProperty("status", "Intent or create result.")
            .stringProperty("changeId", "Selected change.")
            .stringProperty("operationId", "Original create UUID.")
            .objectArrayProperty("intents", "Owned candidates for an ambiguous discovery.")
            .stringProperty("requestDigest", "Exact create request digest.").build();
    }

    @Override public String execute(Map<String, String> params)
    {
        String missing = JsonUtils.requireArguments(params, "repoId", "projectName", "branch", "operation");
        if (missing != null) { return missing; }
        try
        {
            return OpenSpecIntent.execute(new OpenSpecIntent.Request(JsonUtils.extractStringArgument(params, "repoId"),
                JsonUtils.extractStringArgument(params, "projectName"), JsonUtils.extractStringArgument(params, "branch"),
                JsonUtils.extractStringArgument(params, "operation"), JsonUtils.extractStringArgument(params, "changeId"),
                JsonUtils.extractStringArgument(params, "operationId"), JsonUtils.extractStringArgument(params, "requestDigest"),
                JsonUtils.extractStringArgument(params, "runId"), JsonUtils.extractStringArgument(params, "ownerKey"))).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("OpenSpec intent unavailable.").toJson(); }
    }
}
