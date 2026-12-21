package com.haikalat.host.renderer.api.input;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.ItemMesh;
import com.haikalat.host.renderer.api.asset.Model;
import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.asset.Sprite;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/** A cursor, advanced by visit. Expensive model and texture resolution occurs only for a selected row. */
public interface EntityBatch {
    enum Kind { LIVING, DROPPED, THROWN, ORB, BOAT, MINECART, ARROW, PAINTING, TNT, FRAME, EXTENSION }
    enum Layer { OPAQUE, SKIN, ARMOR, TRANSPARENT, EMISSIVE, GLINT }
    enum Rig { CUSTOM, STAND, QUADRUPED, SHEEP, CHICKEN, PLAYER, ZOMBIE, SKELETON, CREEPER, SPIDER, VILLAGER,
        SLIME, MAGMA, SQUID, GHAST, BLAZE, COD, SALMON, GOLEM, ENDERMAN }
    enum Adjustment { NONE, CAT, DROWNED, FOX, PHANTOM, WITHER, PANDA, SHULKER }

    /** Authored joint angles use degrees. The evaluated model receives radians. */
    final class Joints {
        public final Vector3f head = new Vector3f(), body = new Vector3f();
        public final Vector3f rightArm = new Vector3f(), leftArm = new Vector3f();
        public final Vector3f rightLeg = new Vector3f(), leftLeg = new Vector3f();
    }

    enum Range { DEFAULT, EXTENDED, STAND, THROWN, EXTERNAL }

    final class Row {
        public double x,y,z,oldX,oldY,oldZ,minX,minY,minZ,maxX,maxY,maxZ;
        public double size,viewScale;
        public Range range;
        public int age;
        public float yaw,oldYaw,pitch,oldPitch,tick,frozenTick;
        public boolean camera,detached,sleeping,localHidden,noCull,inRange,frozen;
    }

    final class State {
        public final ItemMesh item=new ItemMesh();
        public final GlyphRun name=new GlyphRun();
        public final Tether tether=new Tether();
        public final Joints angles=new Joints();
        public final Biped biped = new Biped();
        public final Art art=new Art();
        public final Display display=new Display();
        public Rig rig=Rig.CUSTOM;
        public Adjustment adjustment=Adjustment.NONE;
        public final org.joml.Quaternionf attachment=new org.joml.Quaternionf();
        public int rollTicks;
        public float sit, lieBack;
        public boolean scared;
        public boolean carrying, creepy, beached, rocking, besideSleeper;
        public float lean, turn;
        public int strikeTicks, flowerTicks, age, bodyTint=-1;
        public float sinceHit, flap0, flap, speed0, speed, grazing, grazingPitch;
        public boolean arms, plate;
        public Kind kind;
        public int texture,light,outline,icon,id,shadowTexture;
        public double x,y,z;
        public float tick,yaw,pitch,width,height,offsetX,offsetY,offsetZ,shadowRadius,shadowStrength;
        public float nameX,nameY,nameZ,nameOffset,background;
        public float body0,body,head0,head,vehicle0,vehicle,scale,attack,walk,stride,bob;
        public float death,flip,bedAngle,bedX,bedZ,swim,flight,flightYaw,textureScale,whiten;
        public float swelling, ageScale;
        public int size;
        public float squish0,squish,tentacle0,tentacle,tilt0,tilt,roll0,roll,rodStep;
        public boolean caveSpider, unhappy;
        public float hurt,damage,bubble,cartPitch,cartYaw,cartX,cartY,cartZ,shake;
        public float leftStroke, rightStroke;
        public Part waterPatch;
        public boolean discrete,hidden,ghost,flames,customOutline,spectator;
        public boolean young,sitting,rider,alive,shaking,sleeping,upsideDown,spinning,injured,player;
        public Sprite fire0,fire1;
    }

    /** Attachment is in the animal's local axes, the holder is relative to its interpolated origin. */
    final class Tether {
        public boolean attached;
        public float bodyYaw;
        public double offsetX, offsetY, offsetZ, holderX, holderY, holderZ;
        public int holderLight;
    }

    final class Motion {
        public final Joints pose=new Joints();
        public final Biped.Offsets offsets = new Biped.Offsets();
        public Rig rig=Rig.CUSTOM;
        public float plateYaw, wobble, headY;
        public float squish,tilt,roll;
        /** One scalar per segment or XYZ triples in model units for orbiting rods. */
        public final float[] segments=new float[36];
        public final float[] legYaw=new float[4], legRoll=new float[4];
        public boolean arms, plate;
        public float body,head,pitch,bob,walk,stride,tick;
    }

    /** A layer borrows the current motion and the player's previous wing angles for one draw. */
    final class Display {
        public Geometry block;
        public int fuse,offset,turn,stepX,stepY,stepZ;
        public float pitch,yaw;
        public boolean glow,occupied;
    }

    enum Framed { SKIP, ITEM, CUSTOM }

    final class Art {
        public int width,height,stepX,stepZ;
        public double x,y,z;
        public Sprite front,back;
    }

    final class Wings {
        public boolean flying, crouching, player;
        public double vertical, speedSquared;
        public float pitch, yaw, roll;
    }

    enum Hat { NONE, PARTIAL, FULL }
    final class Outfit {
        public int local,job,badge;
        public Hat localHat,jobHat;
    }

    final class Surface {
        public float x0,z0,x1,z1,y,brightness;
    }

    interface Visitor { void accept(Row row); }
    interface Layers {
        void material(Model model, int texture, Layer layer, int tint);
        void carried(Geometry block);
        void flower(Part arm, Geometry block);
        void hand(Part arm, ItemMesh item, boolean left, float gripOffset);
        void cape(Part part, int texture, float lift,float swing,float sideways);
        void wings(Model model, Wings motion, int texture, int glint);
        void outfit(Model model, Part head, Outfit layers);
        void beforeExtension();
        void afterExtension();
    }

    void visit(Visitor visitor);
    /** These queries borrow the current entity only. A hit never needs its leash bounds,
     * and the player's passenger chain is relevant only after an ordinary rejection. */
    void bounds(Row row);
    boolean leashBounds(Row row);
    boolean carriesViewer();
    void motion(Row row);
    /** Fills visible-row state. Position, pitch, yaw and tick were already interpolated by the renderer. */
    void sample(State state);
    boolean beginLiving(State state, Matrix4f pose);
    /** Opt in only for ordinary bodies. Animation, layers and all events still run. */
    default boolean canHideBody() { return false; }
    /** Only return a body when every active layer has a known bound and no external draw is involved. */
    default Model boundedBody(State state) { return null; }
    /** Optional second mesh in the same pose, valid only after a successful boundedBody call. */
    default Model boundedLayer() { return null; }
    /** True consumes both the empty name and post events. False consumes neither. */
    default boolean finishHidden(State state) { return false; }
    Model animate(State state, Motion motion);
    void layers(State state, Motion motion, Matrix4fc pose, Layers sink);
    void extension(State state, Matrix4fc pose);
    Framed frameItem(State state,Matrix4f pose);
    void frameExtension(State state,Matrix4fc pose,int light);
    void name(State state, Matrix4fc pose);
    void endLiving(State state, boolean accepted);
    /** Called after the entity callbacks, which may change shadow and fire state. */
    void effects(State state,boolean near);
    int lightAt(int x,int y,int z);
    boolean shadow(int x,int y,int z,Surface out);
}
