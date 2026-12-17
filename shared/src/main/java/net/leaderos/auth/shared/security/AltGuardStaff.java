package net.leaderos.auth.shared.security;

import java.util.ArrayList;
import java.util.List;

/** Formatting shared by the staff alt guard commands on every platform. */
public final class AltGuardStaff {

    private AltGuardStaff() {
    }

    public static boolean isValidName(String name) {
        return name != null && name.matches("[A-Za-z0-9_.*]{1,32}");
    }

    /** Fills the staff check template; the network lists at most 15 names in rank order. */
    public static String formatCheck(String template, String player, AltGuardPolicy.View view, AltGuardPolicy policy) {
        List<String> names = new ArrayList<>();
        for (String key : view.getOrderedAccounts()) {
            if (names.size() == 15) {
                names.add("...");
                break;
            }
            names.add(view.getDisplayNames().getOrDefault(key, key));
        }
        int size = Math.max(view.getOrderedAccounts().size(), view.getRank());
        AltGuardPolicy.Verdict verdict = policy.judge(view);
        return template.replace("{player}", player)
                .replace("{trusted}", Boolean.toString(view.isTrusted()))
                .replace("{reason}", verdict.getReason().name())
                .replace("{rank}", Integer.toString(view.getRank()))
                .replace("{size}", Integer.toString(size))
                .replace("{known}", Boolean.toString(view.isKnown()))
                .replace("{shared}", Boolean.toString(view.isSharedIp()))
                .replace("{action}", verdict.getAction().name())
                .replace("{network}", names.isEmpty() ? "-" : String.join(", ", names));
    }
}
