import id.sahabatnetra.app.Pinhole;

public final class PinholeCheck {
    private static int count = 0;
    private static void check(boolean condition, String message) {
        count++;
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        // 720 x 960 upright frame, 52 degrees horizontal FOV (portrait tablet camera).
        double focal = Pinhole.focal(720, 52);
        check(Math.abs(focal - 738.3) < 1, "focal " + focal);
        // A 1.65 m person 3 m away is 1.65 * focal / 3 = 406 px tall.
        Double person = Pinhole.distance("orang", 200, 606, 960, focal);
        check(person != null && Math.abs(person - 3.0) < .02, "person " + person);
        // A door 2 m away (738 px tall) inside the frame.
        Double door = Pinhole.distance("pintu", 100, 838, 960, focal);
        check(door != null && Math.abs(door - 2.0) < .02, "door " + door);
        check(Pinhole.distance("orang", 0, 500, 960, focal) == null, "cut at the top edge");
        check(Pinhole.distance("orang", 400, 960, 960, focal) == null, "cut at the bottom edge");
        check(Pinhole.distance("laptop", 100, 300, 960, focal) == null, "no typical height");
        System.out.println("Pinhole: " + count + " checks passed");
    }
}
