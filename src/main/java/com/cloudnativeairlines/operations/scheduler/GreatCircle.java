package com.cloudnativeairlines.operations.scheduler;

/** Great-circle distance, used to check an aircraft's range against a leg. */
public final class GreatCircle {

    private static final double EARTH_RADIUS_NM = 3440.065;

    private GreatCircle() {
    }

    /** Distance in nautical miles between two lat/lon points given in degrees. */
    public static double distanceNm(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = p2 - p1;
        double dl = Math.toRadians(lon2 - lon1);
        double a = Math.pow(Math.sin(dp / 2), 2)
                + Math.cos(p1) * Math.cos(p2) * Math.pow(Math.sin(dl / 2), 2);
        return 2 * EARTH_RADIUS_NM * Math.asin(Math.min(1, Math.sqrt(a)));
    }
}
