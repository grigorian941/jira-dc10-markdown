package io.jollydarwin.jira.markdown.plugin;

import com.atlassian.jira.issue.Issue;
import com.atlassian.jira.issue.customfields.impl.GenericTextCFType;
import com.atlassian.jira.issue.customfields.manager.GenericConfigManager;
import com.atlassian.jira.issue.customfields.persistence.CustomFieldValuePersister;
import com.atlassian.jira.issue.customfields.persistence.PersistenceFieldType;
import com.atlassian.jira.issue.fields.CustomField;
import com.atlassian.jira.issue.fields.TextFieldCharacterLengthValidator;
import com.atlassian.jira.issue.fields.layout.field.FieldLayoutItem;
import com.atlassian.jira.security.JiraAuthenticationContext;
import javax.inject.Inject;

import java.util.HashMap;
import java.util.Map;

/**
 * Dedicated multi-line Markdown custom field type ({@code Markdown Field (GFM)}).
 * Stores unlimited Markdown text in {@code customfieldvalue.textvalue} and renders
 * GitHub Flavored Markdown out-of-the-box without requiring manual Field Configuration renderer setup.
 */
public class GfmMarkdownCustomField extends GenericTextCFType {

    private final GfmVelocityHelper gfmVelocityHelper;

    @Inject
    public GfmMarkdownCustomField(
            CustomFieldValuePersister customFieldValuePersister,
            GenericConfigManager genericConfigManager,
            TextFieldCharacterLengthValidator textFieldCharacterLengthValidator,
            JiraAuthenticationContext jiraAuthenticationContext,
            GfmVelocityHelper gfmVelocityHelper) {
        super(
                customFieldValuePersister,
                genericConfigManager,
                textFieldCharacterLengthValidator,
                jiraAuthenticationContext
        );
        this.gfmVelocityHelper = gfmVelocityHelper;
    }

    @Override
    protected PersistenceFieldType getDatabaseType() {
        return PersistenceFieldType.TYPE_UNLIMITED_TEXT;
    }

    @Override
    public Map<String, Object> getVelocityParameters(
            Issue issue,
            CustomField field,
            FieldLayoutItem fieldLayoutItem) {
        Map<String, Object> baseParams = super.getVelocityParameters(issue, field, fieldLayoutItem);
        Map<String, Object> params = baseParams != null ? new HashMap<>(baseParams) : new HashMap<>();
        params.put("gfmHelper", gfmVelocityHelper);
        params.put("issue", issue);
        if (issue != null) {
            if (issue.getKey() != null) {
                params.put("gfmIssueKey", issue.getKey());
            }
            if (issue.getId() != null) {
                params.put("gfmIssueId", String.valueOf(issue.getId()));
            }
        }
        return params;
    }
}
