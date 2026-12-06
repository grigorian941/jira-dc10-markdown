package io.jollydarwin.jira.markdown.config;

import com.atlassian.jira.issue.IssueManager;
import com.atlassian.jira.issue.RendererManager;
import com.atlassian.jira.issue.attachment.TemporaryWebAttachmentManager;
import com.atlassian.jira.issue.customfields.manager.GenericConfigManager;
import com.atlassian.jira.issue.customfields.persistence.CustomFieldValuePersister;
import com.atlassian.jira.issue.fields.TextFieldCharacterLengthValidator;
import com.atlassian.jira.project.ProjectManager;
import com.atlassian.jira.security.JiraAuthenticationContext;
import com.atlassian.jira.security.PermissionManager;
import com.atlassian.sal.api.ApplicationProperties;
import io.jollydarwin.jira.markdown.plugin.GfmVelocityHelper;
import io.jollydarwin.jira.markdown.render.GfmMarkdownService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static com.atlassian.plugins.osgi.javaconfig.OsgiServices.importOsgiService;

/**
 * Platform 7 Spring JavaConfig wiring OSGi host services and internal GFM beans.
 */
@Configuration
public class PluginSpringConfig {

    @Bean
    public RendererManager rendererManager() {
        return importOsgiService(RendererManager.class);
    }

    @Bean
    public ApplicationProperties applicationProperties() {
        return importOsgiService(ApplicationProperties.class);
    }

    @Bean
    public IssueManager issueManager() {
        return importOsgiService(IssueManager.class);
    }

    @Bean
    public PermissionManager permissionManager() {
        return importOsgiService(PermissionManager.class);
    }

    @Bean
    public JiraAuthenticationContext jiraAuthenticationContext() {
        return importOsgiService(JiraAuthenticationContext.class);
    }

    @Bean
    public CustomFieldValuePersister customFieldValuePersister() {
        return importOsgiService(CustomFieldValuePersister.class);
    }

    @Bean
    public GenericConfigManager genericConfigManager() {
        return importOsgiService(GenericConfigManager.class);
    }

    @Bean
    public TextFieldCharacterLengthValidator textFieldCharacterLengthValidator() {
        return importOsgiService(TextFieldCharacterLengthValidator.class);
    }

    @Bean
    public TemporaryWebAttachmentManager temporaryWebAttachmentManager() {
        return importOsgiService(TemporaryWebAttachmentManager.class);
    }

    @Bean
    public ProjectManager projectManager() {
        return importOsgiService(ProjectManager.class);
    }

    @Bean
    public GfmMarkdownService gfmMarkdownService(
            RendererManager rendererManager,
            ApplicationProperties applicationProperties) {
        return new GfmMarkdownService(rendererManager, applicationProperties);
    }

    @Bean
    public GfmVelocityHelper gfmVelocityHelper(GfmMarkdownService gfmMarkdownService) {
        return new GfmVelocityHelper(gfmMarkdownService);
    }
}
