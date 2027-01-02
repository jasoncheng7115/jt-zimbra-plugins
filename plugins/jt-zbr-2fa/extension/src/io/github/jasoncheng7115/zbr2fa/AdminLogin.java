package io.github.jasoncheng7115.zbr2fa;

import java.util.Map;

import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.Element;
import com.zimbra.cs.service.admin.Auth;

/** Zimbra's own login of the Administration Console and its tools; see {@link HalfLogin}. */
final class AdminLogin extends Auth {

    @Override
    public Element handle(Element req, Map<String, Object> context) throws ServiceException {
        return HalfLogin.adminLogin(req, context, r -> super.handle(r, context));
    }
}
