package ru.trafficmarkering.service.auth.impl;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Адрес клиента для лимитов входа.
 * Цепочка на Railway: клиент → edge Railway (дописывает адрес клиента в X-Forwarded-For) → гейтвей Caddy
 * (доверяет edge из 100.64.0.0/10 и дописывает его адрес) → бэк по приватной сети. Поэтому адрес берём
 * справа налево — первый, который не принадлежит нашей инфраструктуре. Всё левее него прислал сам клиент,
 * и подделка там ничего не меняет.
 * null — внешнего адреса нет (локальный запуск или сломанная цепочка прокси): лимиты по адресу тогда
 * не применяются, иначе все клиенты делили бы одну квоту на адрес гейтвея.
 */
final class ClientIp {

    static final String FORWARDED_FOR = "X-Forwarded-For";

    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?::\\d{1,5})?");
    // Только литерал IPv6, начинающийся с цифры или двоеточия: такой InetAddress разбирает без DNS
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:][0-9a-fA-F:.]*");

    private ClientIp() {
    }

    /** Адрес клиента текущего HTTP-запроса; null — запроса нет или адрес не определён */
    static String current() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return of(attributes.getRequest());
        }
        return null;
    }

    static String of(HttpServletRequest request) {
        List<String> hops = new ArrayList<>();
        Enumeration<String> headers = request.getHeaders(FORWARDED_FOR);
        while (headers != null && headers.hasMoreElements()) {
            String header = headers.nextElement();
            if (header != null) {
                hops.addAll(List.of(header.split(",")));
            }
        }
        // Последний хоп — тот, кто открыл соединение с бэком
        hops.add(request.getRemoteAddr());
        for (int i = hops.size() - 1; i >= 0; i--) {
            InetAddress address = parse(hops.get(i));
            if (address == null) {
                // Мусор там, где ждали адрес нашей инфраструктуры: не угадываем
                return null;
            }
            if (!internal(address)) {
                return key(address);
            }
        }
        return null;
    }

    private static InetAddress parse(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.startsWith("[")) {
            int end = value.indexOf(']');
            value = end < 0 ? "" : value.substring(1, end);
        }
        int zone = value.indexOf('%');
        if (zone >= 0) {
            value = value.substring(0, zone);
        }
        var v4 = IPV4.matcher(value);
        if (v4.matches()) {
            byte[] bytes = new byte[4];
            for (int i = 0; i < 4; i++) {
                int octet = Integer.parseInt(v4.group(i + 1));
                if (octet > 255) {
                    return null;
                }
                bytes[i] = (byte) octet;
            }
            return byAddress(bytes);
        }
        if (value.indexOf(':') >= 0 && IPV6.matcher(value).matches()) {
            try {
                return InetAddress.getByName(value);
            } catch (UnknownHostException e) {
                return null;
            }
        }
        return null;
    }

    private static InetAddress byAddress(byte[] bytes) {
        try {
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /** Адреса, которые бывают только у нашей инфраструктуры: локальные, частные, CGNAT edge Railway, ULA */
    static boolean internal(InetAddress address) {
        if (address.isLoopbackAddress() || address.isAnyLocalAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return (bytes[0] & 0xFF) == 100 && (bytes[1] & 0xC0) == 64;
        }
        return (bytes[0] & 0xFE) == 0xFC;
    }

    /** IPv6 — по сети /64: столько адресов провайдер выдаёт одному абоненту, перебор внутри неё бесплатен */
    private static String key(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return address.getHostAddress();
        }
        byte[] network = new byte[16];
        System.arraycopy(bytes, 0, network, 0, 8);
        InetAddress prefix = byAddress(network);
        return (prefix == null ? address.getHostAddress() : prefix.getHostAddress()) + "/64";
    }
}
