package io.github.jasoncheng7115.zbr2fa;

import java.util.List;
import java.util.Map;

import com.zimbra.common.account.Key;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.AdminConstants;
import com.zimbra.common.soap.Element;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.accesscontrol.AdminRight;
import com.zimbra.cs.service.admin.AdminDocumentHandler;
import com.zimbra.soap.DocumentDispatcher;
import com.zimbra.soap.RemovableDocumentService;
import com.zimbra.soap.ZimbraSoapContext;

/**
 * Zimbra's ClearTwoFactorAuthDataRequest (urn:zimbraAdmin) for one account: for a lost phone. Global administrators
 * only. Also works from the server's command line (zmsoap -z), for the case that the administrator lost the phone.
 */
final class AdminService implements RemovableDocumentService {

    @Override
    public void registerHandlers(DocumentDispatcher d) {
        d.registerHandler(AdminConstants.AUTH_REQUEST, new AdminLogin());
        d.registerHandler(AdminConstants.CHANGE_PASSWORD_REQUEST, new PasswordChange.Admin());
        d.registerHandler(AdminConstants.CLEAR_TWO_FACTOR_AUTH_DATA_REQUEST, new Clear());
        d.registerHandler(AdminConstants.SEND_TWO_FACTOR_AUTH_CODE_REQUEST,
                new CodeByMail(AdminConstants.SEND_TWO_FACTOR_AUTH_CODE_RESPONSE));   // login page of the console
    }

    @Override
    public void deregisterHandlers(DocumentDispatcher d) {
        d.registerHandler(AdminConstants.AUTH_REQUEST, new com.zimbra.cs.service.admin.Auth());   // Zimbra's own again
        d.registerHandler(AdminConstants.CHANGE_PASSWORD_REQUEST, new com.zimbra.cs.service.admin.ChangePassword());
        d.unRegisterHandler(AdminConstants.CLEAR_TWO_FACTOR_AUTH_DATA_REQUEST);
        d.unRegisterHandler(AdminConstants.SEND_TWO_FACTOR_AUTH_CODE_REQUEST);
    }

    private static final class Clear extends AdminDocumentHandler {
        @Override
        public Element handle(Element req, Map<String, Object> context) throws ServiceException {
            ZimbraSoapContext zsc = getZimbraSoapContext(context);
            Element e = req.getElement(AdminConstants.E_ACCOUNT);
            Account a = Provisioning.getInstance().get(Key.AccountBy.fromString(e.getAttribute(AdminConstants.A_BY)), e.getText());
            Account admin = globalAdmin(zsc.getAuthToken());
            if (a == null) {
                throw AccountServiceException.NO_SUCH_ACCOUNT(e.getText());
            }
            reset(a, admin);
            return zsc.createElement(AdminConstants.CLEAR_TWO_FACTOR_AUTH_DATA_RESPONSE);
        }

        @Override
        public void docRights(List<AdminRight> relatedRights, List<String> notes) {
            notes.add("Only global administrators.");
        }
    }

    /** @return the administrator, or an error when the session is not one of a global administrator. */
    static Account globalAdmin(AuthToken at) throws ServiceException {
        Account admin = at == null || at.isExpired() || !at.isAdmin() || at.isDelegatedAuth() ? null
                : Provisioning.getInstance().getAccountById(at.getAccountId());
        if (admin == null || !admin.isIsAdminAccount()) {
            throw ServiceException.PERM_DENIED("only global administrators");
        }
        return admin;
    }

    /** Removes everything of the second step and ends the sessions. When it is required, the user sets it up again. */
    static void reset(Account a, Account admin) throws ServiceException {
        SecondStep s = new SecondStep(a, a.getName());
        s.clearData();
        s.endSessions();
        ZimbraLog.security.info("%s: two-factor authentication reset by an administrator, account=%s, admin=%s",
                JtZbr2faExtension.PRODUCT, a.getName(), admin.getName());
    }
}
