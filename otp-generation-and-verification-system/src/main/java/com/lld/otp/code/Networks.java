package com.lld.otp.code;

import com.lld.otp.OtpException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The network a request came from, for per-network limits. An IPv4 address is its own network. An IPv6 subscriber
 * usually gets a whole /64 and can rotate through 2^64 addresses, so IPv6 limits apply to the first four groups. An
 * IPv4-mapped address ("::ffff:192.0.2.1") is its IPv4 address, and a zone id ("%eth0") is ignored.
 */
final class Networks {

    private Networks() {
    }

    static String of(String ip) {
        if (ip == null || ip.isBlank()) {
            throw new OtpException("A request needs the client's network address");
        }
        String address = ip.strip().toLowerCase(Locale.ROOT);
        int zone = address.indexOf('%');
        if (zone >= 0) {
            address = address.substring(0, zone);
        }
        if (!address.contains(":")) {
            return address;
        }
        if (address.contains(".")) {
            return address.substring(address.lastIndexOf(':') + 1);
        }
        try {
            String[] halves = address.split("::", -1);
            List<String> head = halves[0].isEmpty() ? List.of() : List.of(halves[0].split(":"));
            List<String> tail = halves.length > 1 && !halves[1].isEmpty() ? List.of(halves[1].split(":")) : List.of();
            List<String> groups = new ArrayList<>(head);
            for (int i = head.size() + tail.size(); i < 8; i++) {
                groups.add("0");
            }
            groups.addAll(tail);
            List<String> prefix = new ArrayList<>();
            for (String group : groups.subList(0, 4)) {
                prefix.add(Integer.toHexString(Integer.parseInt(group, 16)));
            }
            return String.join(":", prefix) + "::/64";
        } catch (RuntimeException malformed) {
            return address;
        }
    }
}
