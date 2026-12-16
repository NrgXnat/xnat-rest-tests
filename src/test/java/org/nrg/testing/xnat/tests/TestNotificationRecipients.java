package org.nrg.testing.xnat.tests;

import org.nrg.testing.annotations.AddedIn;
import org.nrg.testing.annotations.TestRequires;
import org.nrg.testing.xnat.BaseXnatRestTest;
import org.nrg.testing.xnat.Users;
import org.nrg.testing.xnat.conf.Settings;
import org.nrg.xnat.pogo.users.User;
import org.nrg.xnat.versions.Xnat_1_11_0;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.restassured.http.ContentType.JSON;
import static org.nrg.testing.TestGroups.PREFERENCES;
import static org.testng.Assert.assertEquals;

/**
 * The site-wide recipient lists in Notification Options (New User, Error, Issue and Update) follow the email of each
 * account on them (XNAT-8597). Before, a list kept the email an account had when the account was first put on a list,
 * so saving a list with the account's new address showed the old address again, and notifications kept going there.
 */
@Test(groups = PREFERENCES)
@AddedIn(Xnat_1_11_0.class)
@TestRequires(admin = true)
public class TestNotificationRecipients extends BaseXnatRestTest {
    private static final String NEW_USER_LIST = "emailRecipientNewUserAlert";
    private static final List<String> LISTS = Arrays.asList(NEW_USER_LIST, "emailRecipientErrorMessages", "emailRecipientIssueReports", "emailRecipientUpdate");
    private static final String ALLOW_NON_USERS = "emailAllowNonuserSubscribers";

    private final Map<String, Object> originalSettings = new HashMap<>();

    @BeforeClass(groups = PREFERENCES)
    private void saveSettings() {
        final Map<String, Object> current = mainAdminInterface().readNotificationsConfigurationAsMap();
        for (final String key : LISTS) {
            originalSettings.put(key, current.get(key) == null ? "" : current.get(key));
        }
        if (current.get(ALLOW_NON_USERS) != null) {
            originalSettings.put(ALLOW_NON_USERS, current.get(ALLOW_NON_USERS));
        }
    }

    @AfterClass(groups = PREFERENCES, alwaysRun = true)
    private void restoreSettings() {
        // The server applies one key at a time, in hash order, so restore the lists while non-user addresses are
        // allowed, and put the saved setting back last.
        final Object allowNonUsers = originalSettings.get(ALLOW_NON_USERS);
        final Map<String, Object> lists = new HashMap<>(originalSettings);
        lists.remove(ALLOW_NON_USERS);
        try {
            if (allowNonUsers != null) {
                mainAdminInterface().postToNotificationsConfiguration(Collections.singletonMap(ALLOW_NON_USERS, true));
            }
            mainAdminInterface().postToNotificationsConfiguration(lists);
        } finally {
            if (allowNonUsers != null) {
                mainAdminInterface().postToNotificationsConfiguration(Collections.singletonMap(ALLOW_NON_USERS, allowNonUsers));
            }
        }
    }

    @DataProvider(name = "lists")
    public Object[][] lists() {
        return LISTS.stream().map(list -> new Object[]{list}).toArray(Object[][]::new);
    }

    /**
     * An admin corrects an account's email and saves the list with the new address. The list shows the new address,
     * not the one the account had when it was first put on the list.
     */
    @Test(dataProvider = "lists")
    public void testSavingAListWithAUsersNewEmailKeepsTheNewEmail(final String list) {
        final User user = createUser();
        saveList(list, user.getEmail());
        assertEquals(readList(list), Collections.singleton(user.getEmail()));

        final String newEmail = changeEmail(user);
        saveList(list, newEmail);
        assertEquals(readList(list), Collections.singleton(newEmail));
    }

    /**
     * An account on a list changes its email, and the list isn't saved again. The list shows the new address, and an
     * address that belongs to no account stays as it was entered.
     */
    @Test
    public void testAListFollowsAUsersEmailChange() {
        final User user = createUser();
        final String nonUserAddress = Settings.permuteSeleniumEmail();
        mainAdminInterface().postToNotificationsConfiguration(Collections.singletonMap(ALLOW_NON_USERS, true));
        saveList(NEW_USER_LIST, user.getEmail() + ", " + nonUserAddress);
        assertEquals(readList(NEW_USER_LIST), new HashSet<>(Arrays.asList(user.getEmail(), nonUserAddress)));

        final String newEmail = changeEmail(user);
        assertEquals(readList(NEW_USER_LIST), new HashSet<>(Arrays.asList(newEmail, nonUserAddress)));
    }

    private User createUser() {
        final User user = Users.genericAccount();
        mainAdminInterface().createUser(user);
        return user;
    }

    private String changeEmail(final User user) {
        final String newEmail = Settings.permuteSeleniumEmail();
        mainAdminQueryBase().contentType(JSON).body(Collections.singletonMap("email", newEmail))
                .put(formatXapiUrl("users", user.getUsername())).then().assertThat().statusCode(200);
        user.setEmail(newEmail);
        return newEmail;
    }

    private void saveList(final String list, final String emails) {
        mainAdminInterface().postToNotificationsConfiguration(Collections.singletonMap(list, emails));
    }

    private Set<String> readList(final String list) {
        final Object emails = mainAdminInterface().readNotificationsConfigurationAsMap().get(list);
        final Set<String> addresses = new HashSet<>();
        if (emails != null) {
            for (final String email : emails.toString().split("\\s*,\\s*")) {
                if (!email.trim().isEmpty()) {
                    addresses.add(email.trim());
                }
            }
        }
        return addresses;
    }
}
