package fbsdb;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;

final class ResultLinks {
    static URI parse(String value) {
        URI uri=URI.create(value);
        if(uri.getSchemeSpecificPart().chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid link.");
        if(("https".equalsIgnoreCase(uri.getScheme())||"http".equalsIgnoreCase(uri.getScheme()))
            &&uri.getHost()!=null)return uri;
        if("mailto".equalsIgnoreCase(uri.getScheme())&&uri.isOpaque()
            &&!uri.getSchemeSpecificPart().startsWith("?"))return uri;
        throw new IllegalArgumentException("Only HTTP, HTTPS and mailto links can be opened.");
    }

    static void open(String value)throws IOException {
        URI uri=parse(value);
        if("mailto".equalsIgnoreCase(uri.getScheme()))Desktop.getDesktop().mail(uri);
        else Desktop.getDesktop().browse(uri);
    }
}
