package com.planet.evolution.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * 原创中文国家名字生成器：
 * - 内置 90 个风格各异、辨识度高的文明国名（东方王朝、海洋联邦、北方汗国、城邦议会、荒漠王朝、极光部族等）；
 * - 开局与分裂时自动去重，彻底告别机械的「文明-2 / 文明-3」。
 */
public final class CivNameGenerator {

    private static final List<String> BASE_NAMES = List.of(
            "苍岚王朝", "赤曜联邦", "玄汐公国", "琥珀商盟", "星穹议会",
            "霜羽氏族", "金沙苏丹国", "翡翠海盟", "铁砧堡垒", "白鹭共和",
            "澜月城邦", "凛冬汗国", "紫微圣域", "黑曜帝国", "玉衡联邦",
            "南溟海国", "曙光共和", "蓬莱仙洲", "昆仑神域", "青冥帝国",
            "炎陵王国", "云泽邦联", "朔风汗国", "绯红公国", "银辉议会",
            "琉璃城邦", "磐石联盟", "暮钟王朝", "曦和帝国", "沧溟海盟",
            "赤砂部落", "雪松公国", "翠微王国", "玄铁堡垒", "天枢联邦",
            "长风汗国", "星河商盟", "碧海共和", "丹霞王朝", "寒渊氏族",
            "曜石王国", "流火联邦", "雾隐城邦", "晨曦公国", "北辰帝国",
            "赤壁联盟", "玉门商邦", "龙脊王国", "霜岭部族", "金穗共和",
            "风语联邦", "影月公国", "烈阳汗国", "珊瑚海盟", "苍穹圣域",
            "墨云王朝", "星港城邦", "荒原氏族", "碧穹联邦", "赤松王国",
            "明镜帝国", "潮音海国", "青铜议会", "紫晶商盟", "凛霜公国",
            "燎原部落", "澄渊王朝", "白银堡垒", "飞羽联邦", "玄武帝国",
            "锦瑟城邦", "赤铜王国", "天狼汗国", "琉球海盟", "云端议会",
            "青丘公国", "烈风氏族", "沧澜联邦", "赤霄王朝", "霜星帝国",
            "琥珀城邦", "金乌圣域", "翠林部族", "碧落海国", "玄霜王国",
            "昭明共和", "星火联盟", "铁血汗国", "玉京帝国", "瀚海商盟"
    );

    private static final String[] PREFIXES = {"新", "东", "西", "北", "南", "大", "上", "下", "自由"};
    private static final String[] SPLIT_SUFFIXES = {"自由邦", "新朝", "余部", "商邦", "自治盟", "领"};

    private CivNameGenerator() {}

    /** 从原创国名池中挑选一个未使用的国名；池耗尽时自动加方位前缀去重。 */
    public static String pickUniqueName(Set<String> usedNames, Random random) {
        List<String> available = new ArrayList<>(BASE_NAMES.size());
        for (String name : BASE_NAMES) {
            if (usedNames == null || !usedNames.contains(name)) {
                available.add(name);
            }
        }
        String chosen;
        if (!available.isEmpty()) {
            chosen = available.get(random.nextInt(available.size()));
        } else {
            String base = BASE_NAMES.get(random.nextInt(BASE_NAMES.size()));
            chosen = deduplicateWithPrefixes(base, usedNames);
        }
        if (usedNames != null) usedNames.add(chosen);
        return chosen;
    }

    /** 分裂产生新国家时的命名：60% 全新国名，40% 衍生自母国名。 */
    public static String pickSplitName(String sourceName, Set<String> usedNames, Random random) {
        if (sourceName != null && !sourceName.isBlank() && random.nextDouble() < 0.4) {
            String core = stripSuffix(sourceName.trim());
            if (!core.isEmpty()) {
                for (String suf : SPLIT_SUFFIXES) {
                    String candidate = core + suf;
                    if (usedNames == null || !usedNames.contains(candidate)) {
                        if (usedNames != null) usedNames.add(candidate);
                        return candidate;
                    }
                }
                String prefixed = deduplicateWithPrefixes(core + "邦", usedNames);
                if (usedNames != null) usedNames.add(prefixed);
                return prefixed;
            }
        }
        return pickUniqueName(usedNames, random);
    }

    private static String stripSuffix(String name) {
        String[] tails = {"自由邦", "自治盟", "苏丹国", "王朝", "帝国", "联邦", "公国", "商盟", "议会",
                "氏族", "海盟", "堡垒", "共和", "城邦", "汗国", "圣域", "海国", "王国", "邦联",
                "联盟", "部落", "部族", "商邦", "神域", "仙洲", "新朝", "余部", "领"};
        for (String t : tails) {
            if (name.endsWith(t) && name.length() > t.length() + 1) {
                return name.substring(0, name.length() - t.length());
            }
        }
        return name.length() >= 2 ? name.substring(0, 2) : name;
    }

    private static String deduplicateWithPrefixes(String base, Set<String> usedNames) {
        if (usedNames == null || !usedNames.contains(base)) return base;
        for (String p : PREFIXES) {
            String cand = p + base;
            if (!usedNames.contains(cand)) return cand;
        }
        int idx = 2;
        while (usedNames.contains(base + "·" + idx)) {
            idx++;
        }
        return base + "·" + idx;
    }
}
