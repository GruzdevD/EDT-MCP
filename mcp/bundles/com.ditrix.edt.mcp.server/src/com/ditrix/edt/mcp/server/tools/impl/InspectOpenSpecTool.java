package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;
import com.ditrix.edt.mcp.server.protocol.*;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.OpenSpecContext;

public final class InspectOpenSpecTool implements IMcpTool
{
    public static final String NAME = "inspect_openspec";
    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription() { return "Discover granted OpenSpec inputs or inspect a change status, instructions and validation."; }
    @Override public String getInputSchema()
    {
        return JsonSchemaBuilder.object().stringProperty("repoId","Repository alias.",true).stringProperty("projectName","EDT project.",true)
            .stringProperty("branch","Full checked-out branch.",true).enumProperty("view","Operation.",true,"discovery","read","status","instructions","validate")
            .stringProperty("changeId","Select a permitted change.").stringProperty("path","Exact discovery path for read.")
            .stringProperty("artifact","Artifact ID for instructions.").stringProperty("cursor","Continuation.").build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Whether the request succeeded.",true)
            .booleanProperty("complete","All pages consumed.").objectArrayProperty("files","Authorized inputs.")
            .stringProperty("observedHead","Local HEAD.").objectProperty("data","OpenSpec CLI JSON.")
            .objectProperty("changePrefixes","Operator-granted prefixes and actions for new changes.")
            .integerProperty("exitCode","CLI result.").stringProperty("base64","Exact file bytes.")
            .stringProperty("nextCursor","Continuation.").build();
    }
    @Override public String execute(Map<String,String> params)
    {
        String missing = JsonUtils.requireArguments(params,"repoId","projectName","branch","view");
        if (missing != null) { return missing; }
        try
        {
            return OpenSpecContext.inspect(new OpenSpecContext.Query(JsonUtils.extractStringArgument(params, "repoId"),
                JsonUtils.extractStringArgument(params, "projectName"), JsonUtils.extractStringArgument(params, "branch"),
                JsonUtils.extractStringArgument(params, "view"), JsonUtils.extractStringArgument(params, "changeId"),
                JsonUtils.extractStringArgument(params, "path"), JsonUtils.extractStringArgument(params, "artifact"),
                JsonUtils.extractStringArgument(params, "cursor"))).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("OpenSpec context unavailable.").toJson(); }
    }
}
