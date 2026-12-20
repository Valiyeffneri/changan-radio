package az.c589.radio;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class RadioWords {
    private static final Pattern NOISE = Pattern.compile("[^a-z0-9.]+");
    private static final Pattern END = Pattern.compile("\\.+$");
    private static final Pattern BRAND = Pattern.compile("\\b(fm|radio|radyo|radiosu|radyosu)\\b");
    private static final Pattern COUNT = Pattern.compile("\\b[0-9]{1,4}\\b");
    static String fold(String raw) {
        String normalized = raw.replace('İ','i').toLowerCase(Locale.ROOT)
            .replace('ı','i').replace('ə','e').replace('ş','s').replace('ç','c')
            .replace('ö','o').replace('ü','u').replace('ğ','g').replace(',', '.')
            .replace("f.m.", "fm").replace("ef em","fm").replace("efem","fm")
            .replace("meqa hers","fm").replace(" noqte ",".")
            .replace("f m","fm").replace("taymr","taymer");
        return END.matcher(NOISE.matcher(normalized).replaceAll(" ").trim()).replaceAll("").trim()
                .replace("fm i ","fm ").replace("fm ni ","fm ").replace(" fm in "," fm ");
    }

    static String station(String text) {
        return BRAND.matcher(fold(text)).replaceAll("").replace(" ","").replace(".","")
                .replace("pauer","power").replace("paver","power");
    }

    static int number(String text) {
        Matcher digits = COUNT.matcher(text);
        if (digits.find()) return Integer.parseInt(digits.group());
        String[] ordinals = {"birinci","ikinci","ucuncu","dorduncu","besinci","altinci"};
        String[] units = {"sifir","bir","iki","uc","dord","bes","alti","yeddi","sekkiz","doqquz"};
        String[] tens = {"","on","iyirmi","otuz","qirx","elli","altmis","yetmis","seksen","doxsan"};
        int n = -1;
        for (String word : text.split(" ")) {
            for (int i=0;i<ordinals.length;i++) if (ordinals[i].equals(word)) return i+1;
            for (int i=0;i<units.length;i++) if (units[i].equals(word)) n = Math.max(0,n)+i;
            for (int i=1;i<tens.length;i++) if (tens[i].equals(word)) n = i*10;
        }
        return n;
    }
}

