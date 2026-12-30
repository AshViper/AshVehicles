package com.ashvehicles.crafting;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * 技術ツリー上の1機。レシピの "tree" で、表は dev/tool/tree/build.py。
 *
 * <p>{@code requires} は先に作っておく機体のアイテム id(空なら最初から作れる)。
 * {@code nation} が空のレシピはツリーに載らない。
 */
public record TechNode(String nation, String role, int row, int rank, String requires) {
    public static final TechNode NONE = new TechNode("", "", 0, 0, "");

    public static final Codec<TechNode> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.STRING.fieldOf("nation").forGetter(TechNode::nation),
                    Codec.STRING.fieldOf("role").forGetter(TechNode::role),
                    Codec.INT.fieldOf("row").forGetter(TechNode::row),
                    Codec.INT.fieldOf("rank").forGetter(TechNode::rank),
                    Codec.STRING.optionalFieldOf("requires", "").forGetter(TechNode::requires))
            .apply(instance, TechNode::new));
}
