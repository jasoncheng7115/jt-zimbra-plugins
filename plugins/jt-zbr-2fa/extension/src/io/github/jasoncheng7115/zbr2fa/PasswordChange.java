package io.github.jasoncheng7115.zbr2fa;

import java.util.Map;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.Element;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.service.account.ChangePassword;

/** Zimbra's own password change; a login that must change the password first brings a sealed token, see {@link HalfLogin}. */
final class PasswordChange extends ChangePassword {

    @Override
    public Element handle(Element req, Map<String, Object> context) throws ServiceException {
        return HalfLogin.opened(req, AuthToken.Usage.RESET_PASSWORD, r -> super.handle(r, context));
    }

    /** The same request of the Administration Console. */
    static final class Admin extends com.zimbra.cs.service.admin.ChangePassword {

        @Override
        public Element handle(Element req, Map<String, Object> context) throws ServiceException {
            return HalfLogin.opened(req, AuthToken.Usage.RESET_PASSWORD, r -> super.handle(r, context));
        }
    }
}
