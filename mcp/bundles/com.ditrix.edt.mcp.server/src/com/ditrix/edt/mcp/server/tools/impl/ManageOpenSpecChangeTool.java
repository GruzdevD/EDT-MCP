package com.ditrix.edt.mcp.server.tools.impl;

import java.io.IOException;
import java.util.Map;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.snapshot.OpenSpecLifecycle;

public final class ManageOpenSpecChangeTool implements IMcpTool
{
    public static final String NAME = "manage_openspec_change";
    @Override public String getName() { return NAME; }
    @Override public ResponseType getResponseType() { return ResponseType.JSON; }
    @Override public String getDescription() { return "Create an OpenSpec change or preview and confirm its design/archive commit."; }
    @Override public String getInputSchema()
    {
        return ReadChangeArtifactTool.scopeSchema().enumProperty("operation","Lifecycle operation.",true,"create","preview","read","confirm","replan","relocateEvidence")
            .enumProperty("phase","Phase for preview or confirm.","design","archive")
            .stringProperty("path","OpenSpec path in a preview, or change-relative temporary evidence path.").integerProperty("offset","Byte offset for read.")
            .stringProperty("digest","Expected SHA-256 for evidence relocation.").stringProperty("operationId","Stable request UUID for create; returned plan UUID for confirm.").build();
    }
    @Override public String getOutputSchema()
    {
        return JsonSchemaBuilder.object().booleanProperty("success","Request processed.",true).stringProperty("status","Lifecycle result.")
            .stringProperty("path","OpenSpec path in a preview, or change-relative temporary evidence path.").integerProperty("offset","Byte offset for read.")
            .stringProperty("digest","Expected SHA-256 for evidence relocation.").stringProperty("operationId","Create receipt.").stringProperty("planId","Phase plan UUID.")
            .stringProperty("commitSha","Resulting commit.").stringProperty("parentSha","Parent.").stringProperty("treeId","Reviewed tree.")
            .stringProperty("message","Commit message.").stringArrayProperty("paths","Scope of phase plan.").stringProperty("path","Selected path.").stringProperty("base64","Candidate bytes.")
            .stringProperty("blobId","Git blob ID.").integerProperty("nextOffset","Next byte offset.").booleanProperty("complete","Final page.").build();
    }
    @Override public String execute(Map<String,String> p)
    {
        String missing = JsonUtils.requireArguments(p,"repoId","projectName","branch","changeId","operation");
        if (missing != null) { return missing; }
        try
        {
            if ("relocateEvidence".equals(arg(p,"operation")))
            { return com.ditrix.edt.mcp.server.utils.snapshot.OpenSpecEvidence.relocate(ReadChangeArtifactTool.query(p),arg(p,"path"),arg(p,"digest")).toJson(); }
            return OpenSpecLifecycle.execute(ReadChangeArtifactTool.query(p),arg(p,"operation"),arg(p,"phase"),arg(p,"operationId"),arg(p,"path"),p.containsKey("offset") ? JsonUtils.extractIntArgument(p,"offset",-1) : 0).toJson();
        }
        catch (IOException e) { return ToolResult.error(e.getMessage()).toJson(); }
        catch (RuntimeException | LinkageError e) { return ToolResult.error("Invalid or unavailable change lifecycle operation.").toJson(); }
    }
    private static String arg(Map<String,String> p,String k) { return JsonUtils.extractStringArgument(p,k); }
}
