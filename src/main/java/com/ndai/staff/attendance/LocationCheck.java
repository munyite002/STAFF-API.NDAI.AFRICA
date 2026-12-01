package com.ndai.staff.attendance;

import com.ndai.staff.common.ApiException;
import com.ndai.staff.org.Location;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/** AT-03: where a location requires it, a clock-in must pass the IP allowlist or the geofence. */
final class LocationCheck {

    private LocationCheck() {
    }

    /** True when a check applied and passed; false when the location doesn't check. Throws when it fails. */
    static boolean require(Location l, String ip, BigDecimal lat, BigDecimal lng, Integer accuracy) {
        if (!l.isRequireCheck()) return false;
        if (l.getIpAllowlist() != null && !l.getIpAllowlist().isBlank() && ipAllowed(ip, l.getIpAllowlist())) return true;
        boolean fence = l.getLat() != null && l.getLng() != null && l.getRadiusM() != null;
        if (!fence) throw new ApiException(HttpStatus.FORBIDDEN, "IP_NOT_ALLOWED", "Clock in from the office network");
        if (lat == null || lng == null) throw new ApiException(HttpStatus.FORBIDDEN, "LOCATION_REQUIRED", "Share your location to clock in");
        double d = meters(l.getLat().doubleValue(), l.getLng().doubleValue(), lat.doubleValue(), lng.doubleValue());
        // Reported accuracy worse than the radius fails too: the fix can't prove you're inside.
        if (d > l.getRadiusM() || (accuracy != null && accuracy > l.getRadiusM())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OUTSIDE_GEOFENCE", "You're outside the clock-in area for your location");
        }
        return true;
    }

    /** Haversine distance in metres. */
    static double meters(double lat1, double lng1, double lat2, double lng2) {
        double r = 6_371_000, p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = Math.toRadians(lat2 - lat1), dl = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }

    /** Exact IPs or CIDR ranges (IPv4 and IPv6). */
    static boolean ipAllowed(String ip, String allowlist) {
        if (ip == null) return false;
        return Arrays.stream(allowlist.split(",")).map(String::trim).filter(s -> !s.isEmpty()).anyMatch(rule -> {
            try {
                byte[] addr = InetAddress.getByName(ip).getAddress();
                String[] parts = rule.split("/");
                if (!parts[0].matches("^[0-9a-fA-F:.]+$") || !ip.matches("^[0-9a-fA-F:.]+$")) return false; // literals only, never DNS
                byte[] net = InetAddress.getByName(parts[0]).getAddress();
                if (addr.length != net.length) return false;
                int bits = parts.length > 1 ? Integer.parseInt(parts[1]) : addr.length * 8;
                for (int i = 0; i < bits; i++) {
                    int mask = 1 << (7 - (i % 8));
                    if ((addr[i / 8] & mask) != (net[i / 8] & mask)) return false;
                }
                return true;
            } catch (UnknownHostException | NumberFormatException e) {
                return false;
            }
        });
    }
}
