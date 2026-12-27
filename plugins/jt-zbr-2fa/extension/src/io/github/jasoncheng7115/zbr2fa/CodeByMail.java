package io.github.jasoncheng7115.zbr2fa;

import java.util.Map;

import org.dom4j.QName;

import com.zimbra.common.soap.Element;
import com.zimbra.soap.DocumentHandler;

/**
 * SendTwoFactorAuthCodeRequest. Zimbra's login pages send it before they ask for a code: "email" sends one by mail,
 * "reset" removes one that is still waiting. There are no codes by mail here, so "reset" has nothing to do and
 * "email" is refused. Without an answer the login page shows an error above the field for the code.
 * Nothing is looked up or changed, so no session is needed and the answer says nothing about an account.
 */
final class CodeByMail extends DocumentHandler {

    private final QName response;

    CodeByMail(QName response) {
        this.response = response;
    }

    @Override
    public boolean needsAuth(Map<String, Object> context) {
        return false;
    }

    @Override
    public boolean needsAdminAuth(Map<String, Object> context) {
        return false;
    }

    @Override
    public Element handle(Element req, Map<String, Object> context) throws com.zimbra.common.service.ServiceException {
        Element action = req.getOptionalElement("action");
        String a = action == null ? req.getAttribute("action", "") : action.getTextTrim();
        Element res = getZimbraSoapContext(context).createElement(response);
        res.addNonUniqueElement("status").setText("reset".equals(a) ? "reset succeeded" : "not sent");
        return res;
    }
}
