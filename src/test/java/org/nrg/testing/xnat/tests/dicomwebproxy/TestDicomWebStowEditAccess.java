package org.nrg.testing.xnat.tests.dicomwebproxy;

import io.restassured.response.Response;
import org.nrg.testing.annotations.PluginRequirement;
import org.nrg.testing.annotations.TestRequires;
import org.nrg.testing.dicom.transform.LocallyCacheableDicomTransformation;
import org.nrg.testing.util.RandomHelper;
import org.nrg.testing.xnat.Users;
import org.nrg.xnat.enums.Accessibility;
import org.nrg.xnat.enums.SiteDataRole;
import org.nrg.xnat.pogo.Project;
import org.nrg.xnat.pogo.users.User;
import org.nrg.xnat.pogo.users.UserGroups;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import static org.nrg.testing.TestGroups.PERMISSIONS;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

/**
 * STOW-RS stores only into projects the caller can edit, as the plugin's CONFORMANCE.md §5 says: a site admin, a project owner or
 * member, or an ALL_DATA_ADMIN user. Read access is not enough, whether it comes from a collaborator role, a public or
 * protected project, or ALL_DATA_ACCESS. Each refusal is checked for both the status and that nothing was stored, in
 * the archive or in the project's prearchive.
 */
@TestRequires(specificPluginRequirements = @PluginRequirement(pluginId = "dicomwebplugin"))
@Test(groups = {PERMISSIONS})
public class TestDicomWebStowEditAccess extends BaseDicomWebProxyTest {
    private static final int NOT_AUTHORIZED = 0x0124;

    private User memberUser;        // member of privateProject, collaborator on otherProject
    private User collaboratorUser;   // collaborator on privateProject
    private User changingRoleUser;   // starts as a collaborator on privateProject; the role-change test moves it
    private User outsiderUser;       // no role anywhere
    private User allDataAccessUser;  // ALL_DATA_ACCESS: can read every project, edit none

    private Project privateProject;
    private Project otherProject;
    private Project publicProject;
    private Project protectedProject;

    @BeforeClass(groups = {PERMISSIONS})
    private void setup() {
        memberUser = createGenericUsers(1).get(0);
        collaboratorUser = createUser(Users.genericAccount());
        changingRoleUser = createUser(Users.genericAccount());
        outsiderUser = createUser(Users.genericAccount());
        allDataAccessUser = createUser(Users.genericAccount().dataRole(SiteDataRole.ALL_DATA_ACCESS));

        privateProject = createProject(new Project("DWEditP" + RandomHelper.randomID(6))
                .accessibility(Accessibility.PRIVATE)
                .addMember(memberUser)
                .addCollaborator(collaboratorUser)
                .addCollaborator(changingRoleUser));
        otherProject = createProject(new Project("DWEditO" + RandomHelper.randomID(6))
                .accessibility(Accessibility.PRIVATE)
                .addCollaborator(memberUser));
        publicProject = createProject(new Project("DWEditU" + RandomHelper.randomID(6))
                .accessibility(Accessibility.PUBLIC));
        protectedProject = createProject(new Project("DWEditR" + RandomHelper.randomID(6))
                .accessibility(Accessibility.PROTECTED));

        enableSiteWide();
        setFilterMode("blacklist");
        setProjectList("");
    }

    @AfterClass(alwaysRun = true)
    private void cleanup() {
        resetSiteWideDefaults();
        for (final Project project : new Project[]{privateProject, otherProject, publicProject, protectedProject}) {
            restDriver.deleteProjectSilently(mainAdminUser, project);
        }
    }

    // ==================== Project-scoped STOW-RS ====================

    public void testCollaboratorCannotStoreIntoProject() {
        final Instance instance = instance(1, privateProject);
        final Response response = stowAs(collaboratorUser, projectStowUrl(privateProject), instance.data);
        assertEquals(response.getStatusCode(), 403, "A collaborator (read-only) must not store into the project");
        assertNotStored(privateProject, instance);
    }

    public void testCollaboratorCannotStoreWithDirectArchive() {
        final Instance instance = instance(2, privateProject);
        final Response response = stowAs(collaboratorUser, projectStowUrl(privateProject, "DirectArchive"), instance.data);
        assertEquals(response.getStatusCode(), 403, "A collaborator must not store through DirectArchive either");
        assertNotStored(privateProject, instance);
    }

    public void testNonMemberCannotStoreIntoPublicProject() {
        final Instance instance = instance(3, publicProject);
        final Response response = stowAs(outsiderUser, projectStowUrl(publicProject), instance.data);
        assertEquals(response.getStatusCode(), 403, "Being able to see a public project must not allow storing into it");
        assertNotStored(publicProject, instance);
    }

    public void testNonMemberCannotStoreIntoProtectedProject() {
        final Instance instance = instance(4, protectedProject);
        final Response response = stowAs(outsiderUser, projectStowUrl(protectedProject), instance.data);
        assertEquals(response.getStatusCode(), 403, "A non-member must not store into a protected project");
        assertNotStored(protectedProject, instance);
    }

    public void testAllDataAccessCannotStore() {
        final Instance instance = instance(5, privateProject);
        final Response response = stowAs(allDataAccessUser, projectStowUrl(privateProject), instance.data);
        assertEquals(response.getStatusCode(), 403, "ALL_DATA_ACCESS reads every project but must not store into one");
        assertNotStored(privateProject, instance);
    }

    /**
     * A PROJECT_ID naming another project on a project-scoped URL is rejected, not followed and not ignored. Here the
     * member of privateProject names otherProject, where it is only a collaborator.
     */
    public void testProjectParameterNamingAnotherProjectIsRejected() {
        final Instance instance = instance(6, privateProject);
        final Response response = stowAs(memberUser,
                projectStowUrl(privateProject) + "?PROJECT_ID=" + otherProject.getId(), instance.data);
        assertEquals(response.getStatusCode(), 400, "PROJECT_ID naming another project must be rejected");
        assertNotStored(privateProject, instance);
        assertNotStored(otherProject, instance);
    }

    public void testDestNamingAnotherProjectIsRejected() {
        final Instance instance = instance(14, privateProject);
        final Response response = stowAs(memberUser,
                projectStowUrl(privateProject) + "?dest=/prearchive/projects/" + otherProject.getId(), instance.data);
        assertEquals(response.getStatusCode(), 400, "dest naming another project must be rejected");
        assertNotStored(privateProject, instance);
        assertNotStored(otherProject, instance);
    }

    public void testProjectParameterNamingTheUrlProjectIsAccepted() {
        final Instance instance = instance(15, privateProject);
        final Response response = stowAs(memberUser,
                projectStowUrl(privateProject) + "?PROJECT_ID=" + privateProject.getId(), instance.data);
        assertEquals(response.getStatusCode(), 200, "PROJECT_ID naming the URL's own project is fine");
        assertStored(privateProject, instance);
    }

    /**
     * A change to the user's project role takes effect on the next request.
     */
    public void testRoleChangeTakesEffectImmediately() {
        final Instance asCollaborator = instance(7, privateProject);
        assertEquals(stowAs(changingRoleUser, projectStowUrl(privateProject), asCollaborator.data).getStatusCode(), 403,
                "A collaborator must not store into the project");
        assertNotStored(privateProject, asCollaborator);

        mainAdminInterface().addUserToProject(changingRoleUser, privateProject, UserGroups.MEMBER);
        final Instance asMember = instance(8, privateProject);
        assertEquals(stowAs(changingRoleUser, projectStowUrl(privateProject), asMember.data).getStatusCode(), 200,
                "The same user, promoted to member, may store into the project");
        assertStored(privateProject, asMember);

        mainAdminInterface().addUserToProject(changingRoleUser, privateProject, UserGroups.COLLABORATOR);
        final Instance afterDemotion = instance(9, privateProject);
        assertEquals(stowAs(changingRoleUser, projectStowUrl(privateProject), afterDemotion.data).getStatusCode(), 403,
                "Demoted back to collaborator, the user must not store into the project");
        assertNotStored(privateProject, afterDemotion);
    }

    // ==================== Site-wide STOW-RS ====================

    /**
     * Site-wide STOW routes by the DICOM headers (StudyDescription = project ID). An instance routed to a project the
     * caller can't edit is refused, and nothing reaches that project's prearchive.
     */
    public void testSiteWideRefusesInstanceRoutedToProjectUserCannotEdit() {
        final Instance instance = instance(10, privateProject);
        final Response response = stowAs(outsiderUser, siteStowUrl(), instance.data);
        assertEquals(response.getStatusCode(), 403, "Every instance was refused, so the request is refused");
        assertNotStored(privateProject, instance);
    }

    public void testSiteWideRefusesProjectParameterUserCannotEdit() {
        final Instance instance = instance(11, otherProject);
        final Response response = stowAs(collaboratorUser,
                siteStowUrl() + "?PROJECT_ID=" + privateProject.getId(), instance.data);
        assertEquals(response.getStatusCode(), 403, "PROJECT_ID must not let a collaborator store into the project");
        assertNotStored(privateProject, instance);
    }

    /**
     * One request, two instances: the one routed to the member's project is stored, the one routed to a project where
     * the same user is only a collaborator is refused with failure reason 0x0124 (Refused: not authorized).
     */
    public void testSiteWideStoresAllowedInstancesAndRefusesTheOthers() {
        final Instance allowed = instance(12, privateProject);
        final Instance refused = instance(13, otherProject);
        final Response response = stowAs(memberUser, siteStowUrl(), allowed.data, refused.data);
        assertEquals(response.getStatusCode(), 200, "Some instances were stored, so the request succeeds");
        assertTrue(failureReasons(response).contains(NOT_AUTHORIZED),
                "The refused instance should be reported with failure reason 0x0124. Body: " + response.getBody().asString());
        assertStored(privateProject, allowed);
        assertNotStored(otherProject, refused);
    }

    // ==================== Helpers ====================

    private static final class Instance {
        private final String studyUid;
        private final LocallyCacheableDicomTransformation data;

        private Instance(final String studyUid, final LocallyCacheableDicomTransformation data) {
            this.studyUid = studyUid;
            this.data = data;
        }
    }

    /**
     * One instance with UIDs unique to the case, routed (for site-wide STOW) to the given project.
     */
    private Instance instance(final int caseNumber, final Project routeTo) {
        final String suffix = String.format("8%02d", caseNumber);
        final String studyUid = "2.25." + suffix + "1" + "73010101010101010101010101010101";
        final String seriesUid = "2.25." + suffix + "2" + "73010101010101010101010101010101";
        final String sopUid = "2.25." + suffix + "3" + "73010101010101010101010101010101";
        return new Instance(studyUid, createDataForProject(routeTo.getId(), studyUid, seriesUid, sopUid,
                "dicomweb_stow_edit_access_" + caseNumber + "_" + routeTo.getId()));
    }

    private void assertStored(final Project project, final Instance instance) {
        assertTrue(responseContainsStudyUID(getAsAdmin(projectStudiesUrl(project) + "?StudyInstanceUID=" + instance.studyUid),
                instance.studyUid), "Study " + instance.studyUid + " should be in project " + project.getId());
    }

    private void assertNotStored(final Project project, final Instance instance) {
        assertFalse(responseContainsStudyUID(getAsAdmin(projectStudiesUrl(project) + "?StudyInstanceUID=" + instance.studyUid),
                instance.studyUid), "Study " + instance.studyUid + " must not be in project " + project.getId());
        assertTrue(mainAdminInterface().getPrearchiveEntriesForProject(project).stream()
                        .noneMatch(session -> instance.studyUid.equals(session.getTag())),
                "Study " + instance.studyUid + " must not be in project " + project.getId() + "'s prearchive");
    }

    /**
     * The Failure Reason (0008,1197) of every item in every Failed SOP Sequence (0008,1198) in a STOW-RS response.
     */
    private static java.util.List<Integer> failureReasons(final Response response) {
        final java.util.List<Integer> reasons = new java.util.ArrayList<>();
        final java.util.List<java.util.Map<String, Object>> entries = response.jsonPath().getList("$");
        for (final java.util.Map<String, Object> entry : entries) {
            final Object failed = entry.get("00081198");
            if (!(failed instanceof java.util.Map)) {
                continue;
            }
            final Object items = ((java.util.Map<?, ?>) failed).get("Value");
            if (!(items instanceof java.util.List)) {
                continue;
            }
            for (final Object item : (java.util.List<?>) items) {
                final Object reason = ((java.util.Map<?, ?>) item).get("00081197");
                if (reason instanceof java.util.Map) {
                    final Object value = ((java.util.Map<?, ?>) reason).get("Value");
                    if (value instanceof java.util.List && !((java.util.List<?>) value).isEmpty()) {
                        reasons.add(((Number) ((java.util.List<?>) value).get(0)).intValue());
                    }
                }
            }
        }
        return reasons;
    }

    private User createUser(final User user) {
        mainAdminInterface().createUser(user);
        return user;
    }

    private Project createProject(final Project project) {
        mainAdminInterface().createProject(project);
        return project;
    }
}
