package com.krimzik.spectra.math;

import org.jetbrains.annotations.ApiStatus;

@ApiStatus.Internal
public final class WaveDoubleKnifeEdge {
    private static final double MAX_PARAMETER = 256.0, MAX_COUPLING = 0.999;
    private static final double INVERSE_TWO_PI = 0.5 / Math.PI;
    private static final double[] KRONROD = {0.99565716302580808, 0.011694638867371874, 0.97390652851717172, 0.032558162307964727, 0.93015749135570823, 0.054755896574351996, 0.86506336668898451, 0.075039674810919953, 0.78081772658641690, 0.093125454583697606, 0.67940956829902441, 0.10938715880229764, 0.56275713466860468, 0.12349197626206585, 0.43339539412924719, 0.13470921731147333, 0.29439286270146020, 0.14277593857706008, 0.14887433898163121, 0.14773910490133849, 0.0, 0.14944555400291690};
    private static final double[] GAUSS = {0.066671344308688138, 0.14945134915058059, 0.21908636251598204, 0.26926671930999636, 0.29552422471475287};
    private static final double[][] RADIAL = {
        {1.01164857785214, -0.050597449538582175, 0.0097912874077802567, -0.052080126834862808, -0.0019519516974059396, -0.0014516891472626022, -9.6000088033632226e-05, 3.4721486043450423e-05, -1.2645273642031321e-06, 3.8671321215164764e-06, 7.9890721511407727e-08, 1.3527523782540628e-07, 5.7704217350274247e-09, 1.375986795748029e-09, 1.8984611462307572e-10, -1.1162679348643091e-10, 2.4082839816680622e-12, -7.7577117597874739e-12, -1.2010175462910586e-13, -2.6472566491366178e-13, -6.0595288106131472e-15, 2.1208350837146014e-14},
        {1.0226380633954721, -0.16022041332696579, 0.00079860107356980099, -0.057335449692576507, -0.0025503934615530642, -0.0011394869055022781, -0.00010188753842706354, 7.1211890603610899e-05, -6.4131562340920657e-08, 5.2614238417949401e-06, 1.6584964163649374e-07, 1.3838491819624641e-07, 8.5853267090746002e-09, -1.243946680540432e-09, 2.0101609410620829e-10, -2.7751193346501928e-10, -1.8713529209651384e-12, -1.3286274358370649e-11, -3.9747905293836419e-13, -3.2229118861448664e-13, -2.0971650492981439e-14, 2.4238115242452589e-14},
        {1.013223446960215, -0.27879107279930265, -0.010612671970919236, -0.060859795732732952, -0.0031477997394786291, -0.0005753808340864154, -9.4286194920558127e-05, 0.00011845879753687908, 2.1617854852217778e-06, 6.4768230074771774e-06, 2.8394506310584591e-07, 9.3579469147602758e-08, 1.0848634930204481e-08, -6.8206794560634977e-09, 9.2007435729696098e-11, -5.3264067760466575e-10, -1.3346490925926113e-11, -1.8219488251311078e-11, -9.4197268963734646e-13, -1.3747555989078573e-13, -2.7267879647759163e-14, 5.1505994890211749e-14},
        {0.97869699148032996, -0.40175840290993997, -0.024241304315318294, -0.061526635802820501, -0.0036362814602723843, 0.00029627424020081932, -6.387613477635545e-05, 0.00017259404138801507, 5.6588465690933479e-06, 6.8336630804266194e-06, 4.1377356947175406e-07, -4.1222246408342562e-08, 9.9182038026061751e-09, -1.6314480849351985e-08, -2.8459403143245789e-10, -8.1503649661090168e-10, -3.570653095763926e-11, -1.4686025513622278e-11, -1.554647860472935e-12, 7.2411369286827085e-13, -2.4238115242452589e-14, 9.9982225375116932e-14},
        {0.91526261860920477, -0.52213895747955108, -0.039337022249310252, -0.058058541365908038, -0.0038485063241410523, 0.0014880634093457602, -6.9952669271416173e-07, 0.00022252654416209818, 1.0265469156167312e-05, 5.2019228042428963e-06, 4.8960637738646195e-07, -3.0992044097254562e-07, 8.3280820698613903e-10, -2.8603492181762606e-08, -1.0936096523989479e-09, -8.6269918801291327e-10, -6.5372469132198545e-11, 1.495794686899856e-11, -1.4741697434569792e-12, 2.8407828505255751e-12, 6.2110170308784753e-14, 1.726965711024747e-13},
        {0.82136876340712439, -0.63045219651162065, -0.05437217837081177, -0.049300156993068736, -0.0035678218863929292, 0.0029158723092425529, 0.0001004053356237579, 0.0002467298922914946, 1.4827130606245505e-05, 1.752241030724654e-07, 3.7611309130700554e-07, -7.1196840330420539e-07, -2.2503877031703541e-08, -3.6584133024186111e-08, -2.2602625219834371e-09, -6.7475883070582654e-11, -7.1496380436424462e-11, 9.3665924031153972e-11, 1.6175154718830463e-12, 5.8709259763828105e-12, 3.0297644053065734e-13, 1.484584558600221e-13},
        {0.69940388479610871, -0.7154374844322654, -0.066939445881588663, -0.034734203660622957, -0.002586486530805553, 0.0043348703013889401, 0.00022908605003477264, 0.00021396284819167051, 1.653600127211825e-05, -9.0283943019324022e-06, -1.0985983616343793e-07, -1.1020578199443723e-06, -5.9902341931081018e-08, -2.2802199387222113e-08, -2.8216822689131468e-09, 2.3429538818974688e-09, 2.8135149708778158e-11, 2.0606563882141986e-10, 1.051706969192044e-11, 5.0733404966858558e-12, 6.0292311665600813e-13, -2.9085738290943108e-13},
        {0.55726861408801609, -0.76603553235881272, -0.074028705430099553, -0.015207348983251366, -0.00084006201834609551, 0.0053102917078592608, 0.00034593116382464233, 9.570778667849658e-05, 1.113499037993518e-05, -2.0515234505650578e-05, -1.0272064242425111e-06, -1.0798049282794176e-06, -8.7252807157370379e-08, 3.4909642158065286e-08, -3.1607032484929103e-10, 5.8650112726777762e-09, 3.1370332140764532e-10, 1.8561870565138245e-10, 1.9374207210283541e-11, -1.1259456651358216e-11, 7.5744110132664334e-14, -1.378542804414491e-12},
        {0.40875815927969944, -0.77480317347196759, -0.072980164834062833, 0.0064489263763781394, 0.0014000857753403576, 0.0053183721365867688, 0.00038045005763614624, -0.00010248662056775256, -4.033336789361016e-06, -2.7433826828310747e-05, -1.9229253790159972e-06, -1.1982977527400863e-07, -4.4533991696952044e-08, 1.2513590425481468e-07, 7.0801367157268484e-09, 5.7280968701279152e-09, 5.4483647347747034e-10, -2.9969416419819597e-10, -3.4921821976664882e-12, -4.187551000739413e-11, -2.6298355038061058e-12, -1.0710217172758737e-12},
        {0.27131389710762061, -0.74188585814126851, -0.063102164981205758, 0.02563129098617184, 0.0034271491132770184, 0.0040685964031161826, 0.0002690187604229336, -0.00030429498616698985, -2.3395934121909621e-05, -2.0033800016794906e-05, -1.6501082324535884e-06, 1.6397286945733956e-06, 1.0271028255080822e-07, 1.4230926106531871e-07, 1.2164330159892998e-08, -5.2143248788085026e-09, -1.3084795025417767e-10, -9.8948431887971165e-10, -7.3260082040863585e-11, -1.3109033140660211e-11, -2.8510083053934856e-12, 4.8445932840852114e-12},
        {0.16055123213306144, -0.67704313433829555, -0.047021167433292793, 0.037768204023006777, 0.0043799761181218698, 0.0019220712069465435, 3.8430037490329244e-05, -0.00038088738342147648, -3.0797802423013482e-05, 2.3554008004143451e-06, 3.8347597404581532e-07, 2.4856940696206182e-06, 2.0434886569942016e-07, -3.0507909679123937e-08, -1.2945978794777632e-09, -1.7046748253655844e-08, -1.4216381733155717e-09, -7.6946169160469687e-11, -2.6094982102354845e-11, 1.1423991794593895e-10, 8.9059924693986729e-12, 4.2674231648743091e-12},
        {0.083868293286231757, -0.59675240395666274, -0.029957766799965806, 0.041146775795373243, 0.003947702859669255, -0.00012622079649648917, -0.00016318197079834957, -0.00027652452210197444, -1.6630206510344674e-05, 2.1015411754871042e-05, 2.1177993987650071e-06, 8.9843984953878344e-07, 4.346857795524022e-08, -1.9733272984534122e-07, -1.799271684749328e-08, -1.8537903708490209e-09, -8.0798514601817028e-11, 1.6439956127854263e-09, 1.4813029450287229e-10, 6.7247514578532689e-12, 1.2497778171889617e-12, -1.3799061983968789e-11},
        {0.038240335735858062, -0.51682339144146194, -0.016487339463097231, 0.038030876916604672, 0.0027377809573177797, -0.0012549091446358936, -0.0002139996640727499, -0.00010230178487578566, 2.6000755409526373e-06, 1.9328200236735638e-05, 1.369377659679739e-06, -9.8187590615788178e-07, -1.3012124830222094e-07, -7.7694463284706507e-08, -2.7365241126923669e-09, 1.3851264729992076e-08, 1.3505831916809442e-09, -1.2062022306296398e-10, -3.9898115332243261e-11, -1.2390581320024357e-10, -1.1516891945671613e-11, 6.2443444393368484e-12},
        {0.014581841030262305, -0.44632514387594979, -0.0079364302348821185, 0.032314487375761432, 0.0015947875379104825, -0.0014934327825329306, -0.00015871832352425192, 7.6108980348838845e-06, 8.9492935521604377e-06, 8.199382853678787e-06, 3.4404689093431817e-08, -9.8712943564960163e-07, -6.9354549857615969e-08, 4.8688328846223201e-08, 7.1330885473293218e-09, 2.7327562219338193e-09, -1.2824396242795426e-10, -7.0780901572111353e-10, -5.4734682264754215e-11, 4.2343987328564657e-11, 6.3087269329496126e-12, 3.0509727561437195e-12},
        {0.0039590936215825236, -0.38750610226369075, -0.0031831164500294587, 0.026625453792882975, 0.000847749938935292, -0.0013174801310838293, -9.3280930655514378e-05, 4.2029130949494921e-05, 6.8452223230064619e-06, 1.413901603583184e-06, -3.1944952087821654e-07, -3.9492527811660724e-07, -1.7449688625583755e-09, 3.8965940622569759e-08, 2.276275397905061e-09, -2.1810063231541607e-09, -2.6710592357458083e-10, -7.6028150545661756e-12, 1.5146170982678218e-11, 1.8072165957103042e-11, 3.2588903384578832e-13, -2.1450731989570542e-12},
        {0.00033703346318667742, -0.33917667746975316, -0.0007175497715576775, 0.021880061592058943, 0.00042749712993961879, -0.001055032643856845, -5.0697685289236998e-05, 4.2610403292911707e-05, 3.9455831392458571e-06, -7.6890231755824405e-07, -2.3865090772574899e-07, -9.2028759279631949e-08, 9.9913661357263947e-09, 1.4001241659982469e-08, -1.4873046153989594e-11, -1.2058288595067541e-09, -5.0976839435814593e-11, 7.2308357297046602e-11, 6.4739201031420682e-12, -1.9795723183171819e-12, -5.0109462859640751e-13, -1.9693468634492727e-13},
    };

    private WaveDoubleKnifeEdge() {}

    public static boolean evaluateParaxialProfile(double firstDistance, double middleDistance, double lastDistance, double firstHeight, double secondHeight, double wavelength, double[] field) {
        return evaluateParaxialProfile(firstDistance, middleDistance, lastDistance, firstHeight, secondHeight, 1, 1, wavelength, field);
    }

    public static boolean evaluateParaxialProfile(double firstDistance, double middleDistance, double lastDistance, double firstHeight, double secondHeight, int firstSide, int secondSide, double wavelength, double[] field) {
        return evaluateParaxialProfile(firstDistance, middleDistance, lastDistance, firstHeight, secondHeight, firstSide, secondSide, wavelength, 0.0, field);
    }

    public static boolean evaluateParaxialProfile(double firstDistance, double middleDistance, double lastDistance, double firstHeight, double secondHeight, int firstSide, int secondSide, double wavelength, double minimumFactor, double[] field) {
        if ((firstSide != 1 && firstSide != -1) || (secondSide != 1 && secondSide != -1)) return false;
        if (!(firstDistance > 0.0 && middleDistance > 0.0 && lastDistance > 0.0 && wavelength > 0.0 && Double.isFinite(wavelength) && Double.isFinite(firstDistance + middleDistance + lastDistance) && Double.isFinite(firstHeight) && Double.isFinite(secondHeight))) return false;
        double a = 1.0 / firstDistance, b = 1.0 / middleDistance, c = 1.0 / lastDistance;
        double first = Math.sqrt(a + b), second = Math.sqrt(b + c), scale = Math.sqrt(2.0 / wavelength);
        double middleSlope = (firstHeight - secondHeight) * b;
        double p = scale * ((firstHeight * a + middleSlope) / first), q = scale * ((secondHeight * c - middleSlope) / second);
        p *= firstSide;
        q *= secondSide;
        double coupling = (firstSide * secondSide * b / first) / second;
        return evaluateCompetitive(p, q, coupling, minimumFactor, field);
    }

    public static boolean evaluateProjectedProfile(double a, double b, double c, double h1, double h2, double normalDot, double wavelength, double minimumFactor, double[] field) {
        double total = a + b + c;
        if (!(a > 0.0 && b > 0.0 && c > 0.0 && Double.isFinite(total) && wavelength > 0.0 && Double.isFinite(wavelength) && Math.abs(normalDot) <= 1.0 && Double.isFinite(h1) && Double.isFinite(h2))) return false;
        double v1 = a * ((b + c) / total), v2 = c * ((a + b) / total), cross = a * (c / total) * normalDot;
        double coupling = cross / Math.sqrt(v1 * v2), determinant = (1.0 - coupling) * (1.0 + coupling);
        if (!(Math.abs(coupling) <= MAX_COUPLING && determinant > 0.0)) return false;
        double n1 = h1 / Math.sqrt(v1), n2 = h2 / Math.sqrt(v2);
        double g1 = Math.fma(-coupling, n2, n1), g2 = Math.fma(-coupling, n1, n2);
        double scale = Math.sqrt(2.0 / (wavelength * determinant));
        double excess = 0.5 * Math.fma(n1, g1, n2 * g2) / determinant;
        if (!(excess >= 0.0 && Double.isFinite(excess)) || !evaluateCompetitive(g1 * scale, g2 * scale, coupling, minimumFactor, field)) return false;
        field[2] = excess;
        return true;
    }

    private static boolean evaluateCompetitive(double p, double q, double coupling, double minimumFactor, double[] field) {
        if (minimumFactor > 0.0 && p > 0.0 && q > 0.0 && Math.abs(coupling) <= MAX_COUPLING) {
            double upper = Math.sqrt((1.0 - coupling) * (1.0 + coupling)) / (Math.PI * Math.PI * p * q);
            if (Math.nextUp(upper * 1.000000001) <= minimumFactor) return false;
        }
        return evaluate(p, q, coupling, field);
    }

    public static boolean evaluate(double firstParameter, double secondParameter, double coupling, double[] field) {
        if (!(firstParameter >= 0.0 && firstParameter <= MAX_PARAMETER && secondParameter >= 0.0 && secondParameter <= MAX_PARAMETER && Math.abs(coupling) <= MAX_COUPLING)) return false;
        if (firstParameter == 0.0 && secondParameter == 0.0) {
            field[0] = Math.acos(-coupling) * INVERSE_TWO_PI;
            field[1] = 0.0;
            return true;
        }

        double p = Math.min(firstParameter, secondParameter), q = Math.max(firstParameter, secondParameter);
        field[0] = field[1] = 0.0;
        double difference = q - p, cross = 2.0 * (1.0 - coupling);
        if (!integrate(p, difference, cross, 0.0, 1.0, 0, field)) {
            field[0] = field[1] = Double.NaN;
            return false;
        }

        double normalization = Math.sqrt((1.0 - coupling) * (1.0 + coupling)) * INVERSE_TWO_PI;
        field[0] *= normalization;
        field[1] *= normalization;
        return true;
    }

    private static boolean integrate(double p, double difference, double cross, double lower, double upper, int depth, double[] field) {
        double midpoint = (lower + upper) * 0.5, half = (upper - lower) * 0.5;
        double coarseReal = 0.0, coarseImaginary = 0.0, fineReal = 0.0, fineImaginary = 0.0;
        for (int i = 0; i < KRONROD.length; i += 2) {
            double offset = half * KRONROD[i], weight = KRONROD[i + 1];
            double real = 0.0, imaginary = 0.0;
            for (int side = -1; side <= 1; side += 2) {
                double t = midpoint + side * offset, u = 1.0 - t, delta = u - t;
                double quadratic = delta * delta + cross * t * u;
                double linear = p + difference * t;
                double inverse = 1.0 / (Math.sqrt(quadratic) + linear), scaled = 16.0 * (linear * inverse);
                int segment = Math.min(15, (int) scaled);
                double x = 2.0 * (scaled - segment) - 1.0;
                var coefficients = RADIAL[segment];
                double x2 = x * x, x4 = x2 * x2;
                double r0 = Math.fma(x2, Math.fma(x, coefficients[6], coefficients[4]), Math.fma(x, coefficients[2], coefficients[0]));
                double r1 = Math.fma(x2, Math.fma(x, coefficients[14], coefficients[12]), Math.fma(x, coefficients[10], coefficients[8]));
                double r2 = Math.fma(x2, coefficients[20], Math.fma(x, coefficients[18], coefficients[16]));
                double j0 = Math.fma(x2, Math.fma(x, coefficients[7], coefficients[5]), Math.fma(x, coefficients[3], coefficients[1]));
                double j1 = Math.fma(x2, Math.fma(x, coefficients[15], coefficients[13]), Math.fma(x, coefficients[11], coefficients[9]));
                double j2 = Math.fma(x2, coefficients[21], Math.fma(x, coefficients[19], coefficients[17]));
                double r = Math.fma(x4, Math.fma(x4, r2, r1), r0), j = Math.fma(x4, Math.fma(x4, j2, j1), j0);
                double factor = inverse * inverse;
                real += r * factor;
                imaginary += j * factor;
                if (i == 20) break;
            }
            fineReal += real * weight;
            fineImaginary += imaginary * weight;
            if ((i & 2) != 0) {
                double coarseWeight = GAUSS[i >> 2];
                coarseReal += real * coarseWeight;
                coarseImaginary += imaginary * coarseWeight;
            }
        }

        double error = Math.abs(fineReal - coarseReal) + Math.abs(fineImaginary - coarseImaginary);
        if (error <= 2.0e-10 * (Math.abs(fineReal) + Math.abs(fineImaginary))) {
            field[0] += half * fineReal;
            field[1] += half * fineImaginary;
            return true;
        }
        if (depth == 15) return false;
        return integrate(p, difference, cross, lower, midpoint, depth + 1, field) && integrate(p, difference, cross, midpoint, upper, depth + 1, field);
    }
}