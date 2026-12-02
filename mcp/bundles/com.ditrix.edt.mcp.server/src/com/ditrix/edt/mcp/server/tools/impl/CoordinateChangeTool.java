package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.ChangeTransition;

public final class CoordinateChangeTool implements IMcpTool
{
    public static final String NAME = "coordinate_change";
    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription() { return "Coordinate a harness transition and recover its checkpoint. See get_tool_guide('coordinate_change')."; }
    @Override public String getInputSchema()
    {
        return ReadChangeArtifactTool.scopeSchema().enumProperty("operation","Transition operation.",true,"read","acquire","save","release")
            .stringProperty("sessionId","Owner OpenCode session ID.").stringProperty("replacementId","Canonical transition UUID.")
            .stringProperty("ownerKey","Private 32-byte random key from the originating runtime, lowercase hex.",true)
            .enumProperty("purpose","Transition purpose.","initial","replacement").stringProperty("expectedRevision","Decimal checkpoint revision.")
            .stringProperty("checkpoint","JSON object containing the durable checkpoint.").build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Request processed.",true)
            .stringProperty("status","active, releasing, released, absent, generation_used, revision_conflict, foreign_lock or incomplete_lock.")
            .objectProperty("owner","Lock protocol v1 owner.").integerProperty("revision","Durable checkpoint revision.")
            .objectProperty("checkpoint","Saved checkpoint.").build();
    }
    @Override public String execute(Map<String,String> params)
    {
        String missing = JsonUtils.requireArguments(params,"repoId","projectName","branch","changeId","operation");
        if (missing != null) { return missing; }
        try
        {
            var r = new ChangeTransition.Request(JsonUtils.extractStringArgument(params, "operation"),
                JsonUtils.extractStringArgument(params, "sessionId"), JsonUtils.extractStringArgument(params, "replacementId"),
                JsonUtils.extractStringArgument(params, "purpose"), JsonUtils.extractStringArgument(params, "expectedRevision"),
                JsonUtils.extractStringArgument(params, "checkpoint"));
            return ChangeTransition.execute(ReadChangeArtifactTool.query(params), r,
                JsonUtils.extractStringArgument(params, "ownerKey")).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Invalid transition or unavailable storage.").toJson(); }
    }
}
