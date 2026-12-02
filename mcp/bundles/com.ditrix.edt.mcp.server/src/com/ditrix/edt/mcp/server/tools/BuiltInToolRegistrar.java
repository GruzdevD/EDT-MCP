/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import java.util.ArrayList;
import java.util.List;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.tools.impl.AdoptMetadataObjectTool;
import com.ditrix.edt.mcp.server.tools.impl.ApplyQuickFixTool;
import com.ditrix.edt.mcp.server.tools.impl.AskWorkmateTool;
import com.ditrix.edt.mcp.server.tools.impl.BuildExternalObjectsTool;
import com.ditrix.edt.mcp.server.tools.impl.CancelJobTool;
import com.ditrix.edt.mcp.server.tools.impl.CleanProjectTool;
import com.ditrix.edt.mcp.server.tools.impl.CompareConfigurationsTool;
import com.ditrix.edt.mcp.server.tools.impl.CaptureProjectSnapshotTool;
import com.ditrix.edt.mcp.server.tools.impl.ConfirmProjectCommitTool;
import com.ditrix.edt.mcp.server.tools.impl.InspectProjectSnapshotTool;
import com.ditrix.edt.mcp.server.tools.impl.InspectProjectVersionTool;
import com.ditrix.edt.mcp.server.tools.impl.InspectChangeEvidenceTool;
import com.ditrix.edt.mcp.server.tools.impl.WriteChangeArtifactTool;
import com.ditrix.edt.mcp.server.tools.impl.CoordinateChangeTool;
import com.ditrix.edt.mcp.server.tools.impl.PublishVerifiedCommitTool;
import com.ditrix.edt.mcp.server.tools.impl.PrepareHarnessWorktreeTool;
import com.ditrix.edt.mcp.server.tools.impl.InspectOpenSpecTool;
import com.ditrix.edt.mcp.server.tools.impl.ManageHarnessRunTool;
import com.ditrix.edt.mcp.server.tools.impl.ManageOpenSpecChangeTool;
import com.ditrix.edt.mcp.server.tools.impl.ManageOpenSpecIntentTool;
import com.ditrix.edt.mcp.server.tools.impl.ManageProjectCacheTool;
import com.ditrix.edt.mcp.server.tools.impl.ReadChangeArtifactTool;
import com.ditrix.edt.mcp.server.tools.impl.StageVerifiedEntriesTool;
import com.ditrix.edt.mcp.server.tools.impl.ResolveProjectReviewTool;
import com.ditrix.edt.mcp.server.tools.impl.PreviewProjectCommitTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateGitBranchTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateInfobaseTool;
import com.ditrix.edt.mcp.server.tools.impl.SetInfobaseCredentialsTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateLaunchConfigTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateProjectTool;
import com.ditrix.edt.mcp.server.tools.impl.DebugStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.DebugYaxunitTestsTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteInfobaseTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteLaunchConfigTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteProjectTool;
import com.ditrix.edt.mcp.server.tools.impl.DcsTool;
import com.ditrix.edt.mcp.server.tools.impl.EnableToolsetTool;
import com.ditrix.edt.mcp.server.tools.impl.EvaluateExpressionTool;
import com.ditrix.edt.mcp.server.tools.impl.ExportCommonPictureTool;
import com.ditrix.edt.mcp.server.tools.impl.ExportConfigurationToXmlTool;
import com.ditrix.edt.mcp.server.tools.impl.FindReferencesTool;
import com.ditrix.edt.mcp.server.tools.impl.GenerateTranslationStringsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetApplicationsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetCheckDescriptionTool;
import com.ditrix.edt.mcp.server.tools.impl.GetComparisonNodeTool;
import com.ditrix.edt.mcp.server.tools.impl.GetConfigurationPropertiesTool;
import com.ditrix.edt.mcp.server.tools.impl.GetContentAssistTool;
import com.ditrix.edt.mcp.server.tools.impl.GetEdtVersionTool;
import com.ditrix.edt.mcp.server.tools.impl.GetEventLogTool;
import com.ditrix.edt.mcp.server.tools.impl.GetFormLayoutSnapshotTool;
import com.ditrix.edt.mcp.server.tools.impl.GetFormScreenshotTool;
import com.ditrix.edt.mcp.server.tools.impl.GetJobStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMarkersTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMcpHistoryTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMetadataDetailsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMetadataObjectsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMethodCallHierarchyTool;
import com.ditrix.edt.mcp.server.tools.impl.GetModuleStructureTool;
import com.ditrix.edt.mcp.server.tools.impl.GetObjectsByTagsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetOutgoingStructuresTool;
import com.ditrix.edt.mcp.server.tools.impl.GetPlatformDocumentationTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProblemSummaryTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProfilingResultsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProjectErrorsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetServerStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.GetSubsystemContentTool;
import com.ditrix.edt.mcp.server.tools.impl.GetSymbolInfoTool;
import com.ditrix.edt.mcp.server.tools.impl.GetTagsTool;
import com.ditrix.edt.mcp.server.tools.impl.GetTemplateScreenshotTool;
import com.ditrix.edt.mcp.server.tools.impl.GetToolGuideTool;
import com.ditrix.edt.mcp.server.tools.impl.GetTranslationProjectInfoTool;
import com.ditrix.edt.mcp.server.tools.impl.GetVariablesTool;
import com.ditrix.edt.mcp.server.tools.impl.GoToDefinitionTool;
import com.ditrix.edt.mcp.server.tools.impl.ImportConfigurationFromXmlTool;
import com.ditrix.edt.mcp.server.tools.impl.LaunchTool;
import com.ditrix.edt.mcp.server.tools.impl.ListBreakpointsTool;
import com.ditrix.edt.mcp.server.tools.impl.ListCommonPicturesTool;
import com.ditrix.edt.mcp.server.tools.impl.GitTool;
import com.ditrix.edt.mcp.server.tools.impl.ListGitBranchesTool;
import com.ditrix.edt.mcp.server.tools.impl.ListConfigurationsTool;
import com.ditrix.edt.mcp.server.tools.impl.ListModulesTool;
import com.ditrix.edt.mcp.server.tools.impl.ListYaxunitTestsTool;
import com.ditrix.edt.mcp.server.tools.impl.ListProjectsTool;
import com.ditrix.edt.mcp.server.tools.impl.ListSubsystemsTool;
import com.ditrix.edt.mcp.server.tools.impl.ListToolsetsTool;
import com.ditrix.edt.mcp.server.tools.impl.MergeRulesTool;
import com.ditrix.edt.mcp.server.tools.impl.ReadMethodSourceTool;
import com.ditrix.edt.mcp.server.tools.impl.ReadModuleSourceTool;
import com.ditrix.edt.mcp.server.tools.impl.RemoveBreakpointTool;
import com.ditrix.edt.mcp.server.tools.impl.RenameMetadataObjectTool;
import com.ditrix.edt.mcp.server.tools.impl.ResumeTool;
import com.ditrix.edt.mcp.server.tools.impl.ResyncToDiskTool;
import com.ditrix.edt.mcp.server.tools.impl.RevalidateObjectsTool;
import com.ditrix.edt.mcp.server.tools.impl.RunYaxunitTestsTool;
import com.ditrix.edt.mcp.server.tools.impl.SearchInCodeTool;
import com.ditrix.edt.mcp.server.tools.impl.SetBranchInfobaseTool;
import com.ditrix.edt.mcp.server.tools.impl.SetBreakpointTool;
import com.ditrix.edt.mcp.server.tools.impl.SetVariableTool;
import com.ditrix.edt.mcp.server.tools.impl.ModifyMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.StartProfilingTool;
import com.ditrix.edt.mcp.server.tools.impl.StepTool;
import com.ditrix.edt.mcp.server.tools.impl.StopProfilingTool;
import com.ditrix.edt.mcp.server.tools.impl.SwitchGitBranchTool;
import com.ditrix.edt.mcp.server.tools.impl.TerminateLaunchTool;
import com.ditrix.edt.mcp.server.tools.impl.TranslateConfigurationTool;
import com.ditrix.edt.mcp.server.tools.impl.UpdateDatabaseTool;
import com.ditrix.edt.mcp.server.tools.impl.ValidateQueryTool;
import com.ditrix.edt.mcp.server.tools.impl.ValidateXdtoPackageTool;
import com.ditrix.edt.mcp.server.tools.impl.WaitForBreakTool;
import com.ditrix.edt.mcp.server.tools.impl.WriteModuleSourceTool;
import com.ditrix.edt.mcp.server.tools.impl.selfupdate.PluginCheckForUpdateTool;
import com.ditrix.edt.mcp.server.tools.impl.selfupdate.PluginUpdateTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaGetArtifactsTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaGetExecutionStatusTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaGetFeatureTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaGetLogTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaGetTestReportTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaListFeaturesTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaListLaunchesTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaOpenAllureReportTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaRunByTagsTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaRunFeatureTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaDoctorTool;
import com.ditrix.edt.mcp.server.tools.impl.vanessa.VanessaSetupTool;

/**
 * Registers all built-in MCP tools into an {@link McpToolRegistry}.
 * <p>
 * Extracted from the HTTP transport ({@code McpServer}) so that the catalogue of
 * tools is no longer coupled to the transport: adding a tool touches only this
 * class, and the registry can be populated (and tested) without instantiating
 * the server. {@code McpServer.registerTools()} and {@code Activator} both
 * delegate here.
 */
public final class BuiltInToolRegistrar
{
    private BuiltInToolRegistrar()
    {
        // Utility class
    }

    /**
     * Publishes every built-in tool as the registry's catalogue.
     * <p>
     * The catalogue is built first and handed over in ONE step. This runs on every server
     * start, including a restart while clients - and the in-process bridge - are already
     * calling tools: filling the live registry one tool at a time would let them see a
     * half-populated catalogue and be told that a tool which exists is unknown.
     *
     * @param registry the registry to publish into (its previous contents are replaced)
     */
    public static void registerAll(McpToolRegistry registry)
    {
        List<IMcpTool> catalogue = new ArrayList<>();

        // Built-in tools
        catalogue.add(new GetEdtVersionTool());
        catalogue.add(new GetServerStatusTool());
        catalogue.add(new GetToolGuideTool());
        // Progressive tool disclosure meta-tools (core toolset)
        catalogue.add(new ListToolsetsTool());
        catalogue.add(new EnableToolsetTool());
        catalogue.add(new ListProjectsTool());
        catalogue.add(new GetConfigurationPropertiesTool());
        catalogue.add(new CleanProjectTool());
        catalogue.add(new RevalidateObjectsTool());
        catalogue.add(new ResyncToDiskTool());
        catalogue.add(new ExportConfigurationToXmlTool());
        catalogue.add(new ImportConfigurationFromXmlTool());
        catalogue.add(new BuildExternalObjectsTool());
        catalogue.add(new DeleteProjectTool());
        catalogue.add(new CreateProjectTool());
        catalogue.add(new GetProblemSummaryTool());
        catalogue.add(new ApplyQuickFixTool());
        catalogue.add(new GetProjectErrorsTool());
        catalogue.add(new GetMarkersTool());
        catalogue.add(new GetEventLogTool());
        catalogue.add(new GetMcpHistoryTool());
        catalogue.add(new ListGitBranchesTool());
        catalogue.add(new SwitchGitBranchTool());
        catalogue.add(new SetBranchInfobaseTool());
        catalogue.add(new CreateGitBranchTool());
        catalogue.add(new GitTool());
        catalogue.add(new GetCheckDescriptionTool());
        catalogue.add(new GetContentAssistTool());
        catalogue.add(new GetPlatformDocumentationTool());
        catalogue.add(new GetMetadataObjectsTool());
        catalogue.add(new GetMetadataDetailsTool());
        catalogue.add(new DcsTool());
        catalogue.add(new ListCommonPicturesTool());
        catalogue.add(new ExportCommonPictureTool());
        catalogue.add(new ListSubsystemsTool());
        catalogue.add(new GetSubsystemContentTool());
        catalogue.add(new FindReferencesTool());

        // Tag tools
        catalogue.add(new GetTagsTool());
        catalogue.add(new GetObjectsByTagsTool());

        // Application tools
        catalogue.add(new GetApplicationsTool());
        catalogue.add(new CreateInfobaseTool());
        catalogue.add(new SetInfobaseCredentialsTool());
        catalogue.add(new DeleteInfobaseTool());
        catalogue.add(new UpdateDatabaseTool());
        catalogue.add(new LaunchTool());
        catalogue.add(new ListConfigurationsTool());
        catalogue.add(new CreateLaunchConfigTool());
        catalogue.add(new DeleteLaunchConfigTool());
        catalogue.add(new RunYaxunitTestsTool());
        catalogue.add(new ListYaxunitTestsTool());
        catalogue.add(new AskWorkmateTool());
        catalogue.add(new GetJobStatusTool());
        catalogue.add(new CancelJobTool());
        catalogue.add(new TerminateLaunchTool());

        // Debug inspection tools (breakpoints + suspended state)
        catalogue.add(new SetBreakpointTool());
        catalogue.add(new RemoveBreakpointTool());
        catalogue.add(new ListBreakpointsTool());
        catalogue.add(new WaitForBreakTool());
        catalogue.add(new GetVariablesTool());
        catalogue.add(new SetVariableTool());
        catalogue.add(new StepTool());
        catalogue.add(new ResumeTool());
        catalogue.add(new EvaluateExpressionTool());
        catalogue.add(new DebugYaxunitTestsTool()); // NOSONAR deprecated EDT API used intentionally (no non-deprecated equivalent here)
        catalogue.add(new DebugStatusTool());
        catalogue.add(new StartProfilingTool());
        catalogue.add(new StopProfilingTool());
        catalogue.add(new GetProfilingResultsTool());

        // BSL code analysis tools
        catalogue.add(new ReadModuleSourceTool());
        catalogue.add(new WriteModuleSourceTool());
        catalogue.add(new GetModuleStructureTool());
        catalogue.add(new ListModulesTool());
        catalogue.add(new SearchInCodeTool());
        catalogue.add(new ReadMethodSourceTool());
        catalogue.add(new GetMethodCallHierarchyTool());
        catalogue.add(new GetOutgoingStructuresTool());
        catalogue.add(new GoToDefinitionTool());
        catalogue.add(new GetSymbolInfoTool());
        catalogue.add(new GetFormLayoutSnapshotTool());
        catalogue.add(new GetFormScreenshotTool());
        catalogue.add(new GetTemplateScreenshotTool());
        catalogue.add(new ValidateQueryTool());

        // Metadata refactoring tools (form members are created/edited/removed by their FQNs via
        // create/modify/delete_metadata; the former add_form_*/set_form_item_property/delete_form_item/
        // get_form_structure tools were folded into those + get_metadata_details and removed in F4b).
        catalogue.add(new RenameMetadataObjectTool());
        catalogue.add(new DeleteMetadataTool());
        catalogue.add(new CreateMetadataTool());
        catalogue.add(new ModifyMetadataTool());
        catalogue.add(new AdoptMetadataObjectTool());
        catalogue.add(new ValidateXdtoPackageTool());

        // Three-way configuration comparison (read-only: nothing is ever merged).
        catalogue.add(new CompareConfigurationsTool());
        catalogue.add(new GetComparisonNodeTool());
        catalogue.add(new MergeRulesTool());
        catalogue.add(new CaptureProjectSnapshotTool());
        catalogue.add(new InspectProjectSnapshotTool());
        catalogue.add(new InspectProjectVersionTool());
        catalogue.add(new InspectChangeEvidenceTool());
        catalogue.add(new WriteChangeArtifactTool());
        catalogue.add(new CoordinateChangeTool());
        catalogue.add(new PublishVerifiedCommitTool());
        catalogue.add(new PrepareHarnessWorktreeTool());
        catalogue.add(new InspectOpenSpecTool());
        catalogue.add(new ManageHarnessRunTool());
        catalogue.add(new ManageOpenSpecChangeTool());
        catalogue.add(new ManageOpenSpecIntentTool());
        catalogue.add(new ManageProjectCacheTool());
        catalogue.add(new ReadChangeArtifactTool());
        catalogue.add(new StageVerifiedEntriesTool());
        catalogue.add(new ResolveProjectReviewTool());
        catalogue.add(new PreviewProjectCommitTool());
        catalogue.add(new ConfirmProjectCommitTool());

        // LanguageTool translation tools
        catalogue.add(new GenerateTranslationStringsTool());
        catalogue.add(new TranslateConfigurationTool());
        catalogue.add(new GetTranslationProjectInfoTool());

        // Plugin self-update over git (edt-mcp-vanessa)
        catalogue.add(new PluginCheckForUpdateTool());
        catalogue.add(new PluginUpdateTool());

        // Vanessa Automation BDD tools (edt-mcp-vanessa)
        catalogue.add(new VanessaListLaunchesTool());
        catalogue.add(new VanessaListFeaturesTool());
        catalogue.add(new VanessaGetFeatureTool());
        catalogue.add(new VanessaRunFeatureTool());
        catalogue.add(new VanessaRunByTagsTool());
        catalogue.add(new VanessaGetExecutionStatusTool());
        catalogue.add(new VanessaGetTestReportTool());
        catalogue.add(new VanessaGetLogTool());
        catalogue.add(new VanessaGetArtifactsTool());
        catalogue.add(new VanessaOpenAllureReportTool());
        catalogue.add(new VanessaDoctorTool());
        catalogue.add(new VanessaSetupTool());

        registry.replaceAll(catalogue);
        Activator.logInfo("Registered " + registry.getToolCount() + " MCP tools"); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
