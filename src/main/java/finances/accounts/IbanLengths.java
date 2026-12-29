package finances.accounts;

import java.util.HashMap;
import java.util.Map;

/** How long an IBAN is per country code, from the public IBAN registry: what tells one that is written with odd spaces from ordinary words and numbers. */
final class IbanLengths {

    private static final Map<String, Integer> LENGTHS = read("""
            AD24 AE23 AL28 AT20 AZ28 BA20 BE16 BG22 BH22 BI27 BR29 BY28 CH21 CR22 CY28 CZ24 DE22 DJ27 DK18 DO28 EE20 EG29 ES24 FI18 FK18 FO18 FR27 GB22 GE22
            GI23 GL18 GR27 GT28 HR21 HU28 IE22 IL23 IQ23 IS26 IT27 JO30 KW30 KZ20 LB28 LC32 LI21 LT20 LU20 LV21 LY25 MC27 MD24 ME22 MK19 MN20 MR27 MT31 MU30
            NI28 NL18 NO15 OM23 PK24 PL28 PS29 PT25 QA29 RO24 RS22 RU33 SA24 SC31 SD18 SE24 SI19 SK24 SM27 SO23 ST25 SV28 TL23 TN24 TR26 UA29 VA22 VG24 XK20
            """);

    private IbanLengths() {
    }

    private static Map<String, Integer> read(String text) {
        Map<String, Integer> lengths = new HashMap<>();
        for (String entry : text.strip().split("\\s+")) {
            lengths.put(entry.substring(0, 2), Integer.valueOf(entry.substring(2)));
        }
        return Map.copyOf(lengths);
    }

    /** The length for a country code in any case; 0 for one that has no IBAN. */
    static int of(String country) {
        return LENGTHS.getOrDefault(country.toUpperCase(java.util.Locale.ROOT), 0);
    }
}
