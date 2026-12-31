package com.ashvehicles.client.model.obj;

import javax.annotation.Nullable;

import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.cache.object.GeoCube;
import software.bernie.geckolib.cache.object.GeoQuad;

/**
 * OBJ の1グループから焼いたボーン。形は普通のボーンと同じくキューブ1つの面として持ち、それとは別に頂点ごとの
 * 法線を持つ。
 *
 * <p><b>法線を別に持つ理由。</b>GeckoLib の面（{@link GeoQuad}）が持てる法線は1枚に1本で、立方体の面ならそれで
 * 正しい。曲面を三角形で近似したメッシュを面ごとの法線で照らすと、三角形が1枚ずつ別の明るさになり、胴体が多面体
 * に見える。OBJ の {@code vn} は頂点ごとの向きで、隣り合う面が同じ向きを共有するから曲面が曲面に見える。その差を
 * 捨てないため。
 *
 * <p><b>面は GeckoLib の形のまま持つ。</b>ジオメトリを測る側——{@code BakedGeometry}・履帯・アイコンの構図・
 * 搭載物の寸法——はキューブ→面→頂点を歩くので、OBJ を知らないまま同じ答えを出す。このクラスを知らない
 * レンダラーが描いても、面ごとの法線で平らに照らされるだけで形は正しい。
 */
public final class MeshBone extends GeoBone {
    private final GeoCube mesh;

    /** 面ごとに4頂点×3。{@link #mesh} の面と同じ並び。 */
    private final float[] normals;

    MeshBone(@Nullable GeoBone parent, String name, GeoCube mesh, float[] normals) {
        super(parent, name, null, null, null, null);
        this.mesh = mesh;
        this.normals = normals;
        this.getCubes().add(mesh);
    }

    /** 面ごとに4頂点×3。描くのは {@code BoneMesh}。 */
    public float[] normals() {
        return this.normals;
    }
}
