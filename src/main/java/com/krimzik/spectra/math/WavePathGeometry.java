package com.krimzik.spectra.math;

import org.jetbrains.annotations.ApiStatus;

@ApiStatus.Internal
public final class WavePathGeometry {
    public record Point(double x, double y, double z) {
        public Point {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("Invalid point");
            }
        }

        public double distanceTo(Point other) {
            return Math.sqrt(Math.fma(x - other.x, x - other.x, Math.fma(y - other.y, y - other.y, (z - other.z) * (z - other.z))));
        }
    }

    private static final double KNIFE_EDGE_AMPLITUDE = MaterialAttenuationMath.amplitudeFactor(6.9);
    private static final double ISOLATED_EDGE_MAX_AMPLITUDE = MaterialAttenuationMath.amplitudeFactor(15.0);

    private static final double[][] KNIFE_EDGE_PHASE = {
        {-0.015729774399981137, -0.015834519458446192, -0.00010469761421071869, 6.5967769819624822e-08, 1.8950874418333097e-08, 4.3401100768836187e-10, 6.7238714596129512e-12, 7.1831429693247628e-14},
        {-0.047816758489599015, -0.016251875829615799, -0.0001038106029730675, 2.3605200191040288e-07, 2.3714975330713095e-08, 5.2088963697904944e-10, 7.7594597414076816e-12, 7.4162898044960457e-14},
        {-0.080733467530523628, -0.016663483544023635, -0.0001017815482435994, 4.4789040211379305e-07, 2.9410133134399885e-08, 6.2018379320960548e-10, 8.7739260301589184e-12, 6.4837024638109142e-14},
        {-0.11446348671029018, -0.017064242598861076, -9.833659761016543e-05, 7.0941964962212278e-07, 3.6156732358127996e-08, 7.3084416296609334e-10, 9.6261332238611885e-12, 5.8619775700208265e-14},
        {-0.148979040423839, -0.017447858599839817, -9.3151507748480064e-05, 1.0294734987120746e-06, 4.4055067954795746e-08, 8.4975371184015103e-10, 1.0090206448154504e-11, 8.8817841970012523e-15},
        {-0.18423839514680318, -0.017806631266982311, -8.5846941122686392e-05, 1.4175190746201771e-06, 5.3157277551951765e-08, 9.7012509137073266e-10, 9.7978847257707002e-12, -6.0396132539608516e-14},
        {-0.22018282311413562, -0.018131228310961634, -7.5986141167605492e-05, 1.883105550659625e-06, 6.3422576912497419e-08, 1.0797318594768512e-09, 8.1726847511731648e-12, -1.8118839761882555e-13},
        {-0.25673310964548796, -0.018410458227525, -6.3077162243326337e-05, 2.4348658786144117e-06, 7.464897261444392e-08, 1.1580763015217599e-09, 4.3963721552131574e-12, -3.7836400679225335e-13},
        {-0.29378562414904652, -0.018631066405650699, -4.6582960631071958e-05, 3.0788533920411698e-06, 8.6374011054601851e-08, 1.172891117562358e-09, -2.6532109842491991e-12, -6.4126481902349042e-13},
        {-0.33120803871509719, -0.018777595023320735, -2.5944136641927774e-05, 3.8159384928571072e-06, 9.7738469206909429e-08, 1.0765142111068826e-09, -1.4431122963287635e-11, -1.0587086762825493e-12},
        {-0.36883488059932784, -0.018832369818714334, -6.20871890320146e-07, 4.6379648471206458e-06, 1.0731362404259315e-07, 8.0234419108649035e-10, -3.2567171182051879e-11, -1.5649703755116207e-12},
        {-0.40646325960213342, -0.018775706481612892, 2.9837718338046604e-05, 5.5224298890488299e-06, 1.1291042933958551e-07, 2.6531354890835246e-10, -5.8414384440652611e-11, -2.1209700662438991e-12},
        {-0.44384933121300335, -0.018586464287588346, 6.5687869481665523e-05, 6.425729612846709e-06, 1.114246613032055e-07, -6.3006933004317034e-10, -9.2136243079465885e-11, -2.6396662633487722e-12},
        {-0.4807063460797909, -0.018243107761981264, 0.00010684211208503332, 7.2756678339280789e-06, 9.8833872030912318e-08, -1.966155238619649e-09, -1.30952915178284e-10, -2.8030910925735952e-12},
        {-0.51670547812580714, -0.017725452297822838, 0.00015267754754101203, 7.965195897130517e-06, 7.0550013608894346e-08, -3.7630984994763139e-09, -1.6680301584415247e-10, -2.1387336346379016e-12},
        {-0.55148095351829141, -0.017017236123880786, 0.00020181953511834352, 8.3513317984396096e-06, 2.2413149308730951e-08, -5.8995279772489084e-09, -1.8381990374294332e-10, -1.4210854715202004e-14},
        {-0.58464117888254152, -0.01610953190592232, 0.00025194962694750737, 8.2655436670631133e-06, -4.7404177166976424e-08, -8.0143589542558402e-09, -1.5834317190766001e-10, 3.9683811792201595e-12},
        {-0.61578734434344329, -0.015004733366225917, 0.00029972913066423409, 7.5430974926793404e-06, -1.3561434687725527e-07, -9.4425494090444317e-09, -6.547398734291221e-11, 9.4431129582517315e-12},
        {-0.64454002469509086, -0.013720402841645343, 0.0003409686647553407, 6.075805949135038e-06, -2.3097976137309573e-07, -9.2906282667115647e-09, 1.0372580572237666e-10, 1.4392043112820829e-11},
        {-0.67057233374018788, -0.012291726627321684, 0.00037117153940905475, 3.8812510789743015e-06, -3.1347213247379102e-07, -6.776133432140341e-09, 3.1733327077176909e-10, 1.5099033134902129e-11},
        {-0.69364526101102919, -0.010770971124891254, 0.00038647959994667774, 1.1612753152423494e-06, -3.5823989734395933e-07, -1.8272499069382775e-09, 4.8939965968664012e-10, 8.0966344739863416e-12},
        {-0.71363775272045049, -0.0092226301951929962, 0.00038482519623262313, -1.6960293467427334e-06, -3.4565807166542228e-07, 4.3888137568615093e-09, 5.1046467053339484e-10, -5.7909232964448165e-12},
        {-0.73056263885891271, -0.0077142969440058828, 0.00036682168460684195, -4.2087023186532235e-06, -2.7369635927088076e-07, 9.6377461566987677e-09, 3.2966779306420335e-10, -1.9074519741479889e-11},
        {-0.7445616677798006, -0.0063054474908242619, 0.00033583741733574026, -5.9714032060176336e-06, -1.6333024101949922e-07, 1.1817713918560457e-08, 2.5539362291659984e-11, -2.2193802351466729e-11},
        {-0.75587922059560853, -0.0050380406330778615, 0.00029702615039004085, -6.8131614856525857e-06, -4.9463029547225368e-08, 1.0432360308954003e-08, -2.3283783234795408e-10, -1.3201884030422661e-11},
        {-0.7648221765966956, -0.0039324922622871461, 0.00025573100301977034, -6.8350032037534092e-06, 3.8015266389662683e-08, 6.8777441519785043e-09, -3.2628589413663533e-10, -4.5830006456526462e-13},
        {-0.77171810964861431, -0.0029898839972440916, 0.00021610580405237174, -6.3073090996734749e-06, 8.769667032837436e-08, 3.1722562354730144e-09, -2.7214761000315946e-10, 6.9455552420549793e-12},
        {-0.77688242474361602, -0.0021981374418386934, 0.00018056002165060933, -5.5182693213806644e-06, 1.051788183943636e-07, 5.4306958929828397e-10, -1.6453376855407598e-10, 7.58859641791787e-12},
        {-0.78059891503265877, -0.0015387356932363982, 0.00014998358854808653, -4.6773776711805937e-06, 1.0273396789869937e-07, -8.5024653984078213e-10, -7.4021018481307266e-11, 5.1727511163335294e-12},
        {-0.78311225865171907, -0.00099172241660488991, 0.00012430239761532762, -3.8987156323333494e-06, 9.1069595603392173e-08, -1.3745493632200123e-09, -1.9709985379923189e-11, 2.7142732506035827e-12},
        {-0.78462827142392788, -0.00053849580257739338, 0.00010298274083249574, -3.2269514094185325e-06, 7.6784489452894761e-08, -1.4312373508573728e-09, 6.2349994958688093e-12, 1.1439738045737613e-12},
        {-0.78531796438990642, -0.00016294398947093447, 8.5351534742493371e-05, -2.6683849737585419e-06, 6.3102371790531298e-08, -1.2863803355855907e-09, 1.5842426329126802e-11, 3.2684965844964609e-13}
    };

    private WavePathGeometry() {}

    public static Point reflectionPoint(Point source, Point receiver, Point planePoint, Point planeNormal) {
        double nx = planeNormal.x();
        double ny = planeNormal.y();
        double nz = planeNormal.z();
        double normSquared = Math.fma(nx, nx, Math.fma(ny, ny, nz * nz));
        if (!(normSquared > 0.0)) {
            throw new IllegalArgumentException("Zero plane normal");
        }

        double inverseNorm = 1.0 / Math.sqrt(normSquared);
        nx *= inverseNorm;
        ny *= inverseNorm;
        nz *= inverseNorm;

        double sourceSide = Math.fma(source.x() - planePoint.x(), nx, Math.fma(source.y() - planePoint.y(), ny, (source.z() - planePoint.z()) * nz));
        double receiverSide = Math.fma(receiver.x() - planePoint.x(), nx, Math.fma(receiver.y() - planePoint.y(), ny, (receiver.z() - planePoint.z()) * nz));
        if (sourceSide * receiverSide <= 0.0) {
            return null;
        }

        double mirrorX = source.x() - 2.0 * sourceSide * nx;
        double mirrorY = source.y() - 2.0 * sourceSide * ny;
        double mirrorZ = source.z() - 2.0 * sourceSide * nz;

        double denominator = sourceSide + receiverSide;
        if (denominator == 0.0) {
            return null;
        }

        double t = sourceSide / denominator;
        return new Point(Math.fma(receiver.x() - mirrorX, t, mirrorX), Math.fma(receiver.y() - mirrorY, t, mirrorY), Math.fma(receiver.z() - mirrorZ, t, mirrorZ));
    }

    public static Point refractedDirection(Point incident, Point boundaryNormal, double speedBefore, double speedAfter) {
        if (!(Double.isFinite(speedBefore) && speedBefore > 0.0 && Double.isFinite(speedAfter) && speedAfter > 0.0)) {
            throw new IllegalArgumentException("Invalid medium speed");
        }

        double ix = incident.x();
        double iy = incident.y();
        double iz = incident.z();
        double nx = boundaryNormal.x();
        double ny = boundaryNormal.y();
        double nz = boundaryNormal.z();
        double incidentLength = Math.sqrt(Math.fma(ix, ix, Math.fma(iy, iy, iz * iz)));
        double normalLength = Math.sqrt(Math.fma(nx, nx, Math.fma(ny, ny, nz * nz)));
        if (!(incidentLength > 0.0 && normalLength > 0.0)) {
            throw new IllegalArgumentException("Zero direction");
        }

        ix /= incidentLength;
        iy /= incidentLength;
        iz /= incidentLength;
        nx /= normalLength;
        ny /= normalLength;
        nz /= normalLength;

        double cosine = Math.fma(ix, nx, Math.fma(iy, ny, iz * nz));
        if (cosine < 0.0) {
            throw new IllegalArgumentException("Normal must point into second medium");
        }

        double ratio = speedAfter / speedBefore;
        double tx = ratio * (ix - cosine * nx);
        double ty = ratio * (iy - cosine * ny);
        double tz = ratio * (iz - cosine * nz);
        double tangentialSquared = Math.fma(tx, tx, Math.fma(ty, ty, tz * tz));
        if (tangentialSquared > 1.0) {
            return null;
        }

        double normalComponent = Math.sqrt(Math.max(0.0, 1.0 - tangentialSquared));
        return new Point(Math.fma(normalComponent, nx, tx), Math.fma(normalComponent, ny, ty), Math.fma(normalComponent, nz, tz));
    }

    public static Point diffractionPoint(Point source, Point receiver, Point start, Point end) {
        double ex = end.x() - start.x(), ey = end.y() - start.y(), ez = end.z() - start.z();
        double length = Math.sqrt(Math.fma(ex, ex, Math.fma(ey, ey, ez * ez)));
        if (!(length > 0.0 && Double.isFinite(length))) return null;
        double ux = ex / length, uy = ey / length, uz = ez / length;
        double sx = source.x() - start.x(), sy = source.y() - start.y(), sz = source.z() - start.z();
        double rx = receiver.x() - start.x(), ry = receiver.y() - start.y(), rz = receiver.z() - start.z();
        double a = Math.fma(sx, ux, Math.fma(sy, uy, sz * uz));
        double b = Math.fma(rx, ux, Math.fma(ry, uy, rz * uz));
        double ax = Math.fma(-a, ux, sx), ay = Math.fma(-a, uy, sy), az = Math.fma(-a, uz, sz);
        double bx = Math.fma(-b, ux, rx), by = Math.fma(-b, uy, ry), bz = Math.fma(-b, uz, rz);
        double first = Math.sqrt(Math.fma(ax, ax, Math.fma(ay, ay, az * az)));
        double second = Math.sqrt(Math.fma(bx, bx, Math.fma(by, by, bz * bz)));
        if (!(first > 0.0 && second > 0.0 && Double.isFinite(first + second))) return null;
        double position = Math.fma(b - a, first / (first + second), a);
        if (!(position > 0.0 && position < length)) return null;
        return new Point(Math.fma(ux, position, start.x()), Math.fma(uy, position, start.y()), Math.fma(uz, position, start.z()));
    }

    public static Point diffractionPoint(Point source, Point receiver, int x, int y, int z, int axis, int length) {
        double position = diffractionOffset(source.x(), source.y(), source.z(), receiver, x, y, z, axis, length);
        if (!Double.isFinite(position)) return null;
        return switch (axis) {
            case 0 -> new Point(x + position, y, z);
            case 1 -> new Point(x, y + position, z);
            default -> new Point(x, y, z + position);
        };
    }

    public static double diffractionOffset(double sourceX, double sourceY, double sourceZ, Point receiver, int x, int y, int z, int axis, int length) {
        if (length <= 0) return Double.NaN;
        double sx = sourceX - x, sy = sourceY - y, sz = sourceZ - z;
        double rx = receiver.x() - x, ry = receiver.y() - y, rz = receiver.z() - z;
        double a, b, first, second;
        switch (axis) {
            case 0 -> {
                a = sx;
                b = rx;
                first = Math.sqrt(Math.fma(sy, sy, sz * sz));
                second = Math.sqrt(Math.fma(ry, ry, rz * rz));
            }
            case 1 -> {
                a = sy;
                b = ry;
                first = Math.sqrt(Math.fma(sx, sx, sz * sz));
                second = Math.sqrt(Math.fma(rx, rx, rz * rz));
            }
            case 2 -> {
                a = sz;
                b = rz;
                first = Math.sqrt(Math.fma(sx, sx, sy * sy));
                second = Math.sqrt(Math.fma(rx, rx, ry * ry));
            }
            default -> throw new IllegalArgumentException("Invalid edge axis");
        }

        double sum = first + second;
        if (!(first > 0.0 && second > 0.0 && Double.isFinite(sum))) return Double.NaN;
        double position = Math.fma(b - a, first / sum, a);
        return position > 0.0 && position < length ? position : Double.NaN;
    }

    public static boolean parallelDiffractionPositions(double source, double receiver, double first, double middle, double last, double firstMin, double firstMax, double secondMin, double secondMax, double[] positions) {
        double total = first + middle + last;
        if (!(first > 0.0 && middle > 0.0 && last > 0.0 && Double.isFinite(total))) return false;
        double delta = receiver - source;
        double a = Math.fma(delta, first / total, source);
        double b = Math.fma(-delta, last / total, receiver);
        if (!(a > firstMin && a < firstMax && b > secondMin && b < secondMax)) return false;
        positions[0] = a;
        positions[1] = b;
        return true;
    }

    public static boolean perpendicularDiffractionPositions(Point source, Point receiver, Point firstStart, int firstAxis, double firstLength, Point secondStart, int secondAxis, double secondLength, double[] positions) {
        if (!(firstAxis >= 0 && firstAxis < 3 && secondAxis >= 0 && secondAxis < 3 && firstAxis != secondAxis && firstLength > 0.0 && secondLength > 0.0 && Double.isFinite(firstLength + secondLength))) return false;
        int thirdAxis = 3 - firstAxis - secondAxis;
        double firstOrigin = coordinate(secondStart, firstAxis), secondOrigin = coordinate(firstStart, secondAxis);
        double sourceAlong = coordinate(source, firstAxis) - firstOrigin, receiverAlong = coordinate(receiver, secondAxis) - secondOrigin;
        double first = Math.hypot(coordinate(source, secondAxis) - secondOrigin, coordinate(source, thirdAxis) - coordinate(firstStart, thirdAxis));
        double middle = Math.abs(coordinate(secondStart, thirdAxis) - coordinate(firstStart, thirdAxis));
        double last = Math.hypot(coordinate(receiver, firstAxis) - firstOrigin, coordinate(receiver, thirdAxis) - coordinate(secondStart, thirdAxis));
        double scale = Math.max(Math.max(first, last), Math.max(middle, Math.max(Math.abs(sourceAlong), Math.abs(receiverAlong))));
        if (!(first > 0.0 && last > 0.0 && Double.isFinite(scale))) return false;
        double a = first / scale, b = middle / scale, c = last / scale, s = Math.abs(sourceAlong) / scale, r = Math.abs(receiverAlong) / scale;
        if (!(a > 0.0 && c > 0.0)) return false;
        double y = 0.0;
        if (r > 0.0) {
            if (b == 0.0 && a * c >= r * s) return false;
            double low = 0.0, high = r;
            y = r * (0.5 + 0.5 * (b / (b + c)));
            boolean converged = false;
            for (int iteration = 0; iteration < 64; iteration++) {
                double transverse = Math.sqrt(y * y + b * b), span = a + transverse;
                double left = Math.sqrt(s * s + span * span), delta = y - r, right = Math.sqrt(delta * delta + c * c);
                if (!(transverse > 0.0 && left > 0.0 && right > 0.0)) return false;
                double along = y / transverse, normal = b / transverse, direction = span / left;
                double incoming = direction * along, outgoing = -delta / right;
                double ratio = s / left, endRatio = c / right;
                double gradient = incoming - outgoing;
                if (incoming > 0.5 && outgoing > 0.5) gradient = (endRatio * endRatio - ratio * ratio - direction * direction * normal * normal) / (incoming + outgoing);
                if (gradient == 0.0) {
                    converged = true;
                    break;
                }
                if (gradient > 0.0) high = y;
                else low = y;
                double curvature = ratio * ratio * along * along / left + direction * normal * normal / transverse + endRatio * endRatio / right;
                double next = y - gradient / curvature;
                if (next == y || high - low <= 8.0 * Math.ulp(y)) {
                    converged = true;
                    break;
                }
                if (!(next > low && next < high)) next = (low + high) * 0.5;
                y = next;
            }
            if (!converged) return false;
        }

        double transverse = Math.sqrt(y * y + b * b);
        if (!(transverse > 0.0)) return false;
        double firstPosition = Math.fma(sourceAlong, transverse / (a + transverse), firstOrigin);
        double secondPosition = secondOrigin + Math.copySign(y * scale, receiverAlong);
        double firstMin = coordinate(firstStart, firstAxis), secondMin = coordinate(secondStart, secondAxis);
        if (!(firstPosition > firstMin && firstPosition < firstMin + firstLength && secondPosition > secondMin && secondPosition < secondMin + secondLength)) return false;
        positions[0] = firstPosition;
        positions[1] = secondPosition;
        return true;
    }

    private static double coordinate(Point point, int axis) {
        return axis == 0 ? point.x() : axis == 1 ? point.y() : point.z();
    }

    public static double isolatedDoubleEdgeMaximumAmplitudeFactor() {
        return ISOLATED_EDGE_MAX_AMPLITUDE * ISOLATED_EDGE_MAX_AMPLITUDE;
    }

    public static double isolatedDoubleEdgeAmplitudeFactor(double firstFactor, double secondFactor, double a, double b, double c) {
        if (!(firstFactor >= 0.0 && firstFactor <= ISOLATED_EDGE_MAX_AMPLITUDE && secondFactor >= 0.0 && secondFactor <= ISOLATED_EDGE_MAX_AMPLITUDE && a > 0.0 && b > 0.0 && c > 0.0 && Double.isFinite(a + b + c))) return Double.NaN;
        double correction = b * (a + b + c) / ((a + b) * (b + c));
        if (!(correction > 0.0 && correction <= 1.0)) {
            double left = a + b;
            correction = b / left + (a / left) * (b / (b + c));
        }
        return firstFactor * secondFactor * Math.sqrt(correction);
    }

    public static double knifeEdgeLossDb(double wavelength, double distanceToEdge, double distanceFromEdge, double obstructionHeight) {
        double v = knifeEdgeParameter(wavelength, distanceToEdge, distanceFromEdge, obstructionHeight);
        if (v <= -0.78) {
            return 0.0;
        }

        double shifted = v - 0.1;
        return Math.max(0.0, 6.9 + 20.0 * Math.log10(Math.sqrt(shifted * shifted + 1.0) + shifted));
    }

    public static double knifeEdgeAmplitudeFactor(double wavelength, double distanceToEdge, double distanceFromEdge, double obstructionHeight) {
        return knifeEdgeAmplitudeFactor(knifeEdgeParameter(wavelength, distanceToEdge, distanceFromEdge, obstructionHeight));
    }

    public static double knifeEdgeAmplitudeFactor(double v) {
        if (v <= -0.78) return 1.0;
        double shifted = v - 0.1;
        double denominator = Math.sqrt(shifted * shifted + 1.0) + shifted;
        if (!Double.isFinite(denominator)) throw new IllegalArgumentException("Invalid attenuation");
        return KNIFE_EDGE_AMPLITUDE / denominator;
    }

    public static double knifeEdgeShadowPhaseOffsetRadians(double parameter) {
        if (!(parameter >= 0.0 && Double.isFinite(parameter))) throw new IllegalArgumentException("Invalid shadow parameter");
        if (parameter == 0.0) return 0.0;
        double scaled = 32.0 * (parameter / (1.0 + parameter));
        int segment = Math.min(31, (int) scaled);
        double x = 2.0 * (scaled - segment) - 1.0;
        var c = KNIFE_EDGE_PHASE[segment];
        return ((((((c[7] * x + c[6]) * x + c[5]) * x + c[4]) * x + c[3]) * x + c[2]) * x + c[1]) * x + c[0];
    }

    public static double knifeEdgeParameter(double wavelength, double distanceToEdge, double distanceFromEdge, double obstructionHeight) {
        if (!(Double.isFinite(wavelength) && wavelength > 0.0 && Double.isFinite(distanceToEdge) && distanceToEdge > 0.0 && Double.isFinite(distanceFromEdge) && distanceFromEdge > 0.0 && Double.isFinite(obstructionHeight))) {
            throw new IllegalArgumentException("Invalid diffraction geometry");
        }

        return obstructionHeight * Math.sqrt(2.0 * (distanceToEdge + distanceFromEdge) / (wavelength * distanceToEdge * distanceFromEdge));
    }
}