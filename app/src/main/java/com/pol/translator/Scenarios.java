package com.pol.translator;

/**
 * Speech levels and ready-made situations (context, key terms, phrases) for accurate live translation.
 * Korean phrases are in 하십시오체 with honorific vocabulary.
 */
final class Scenarios {

    /** Speech levels offered in settings. */
    static final int TOP = 0, POLITE = 1, FRIENDLY = 2;
    static final String[] TONE_NAMES = {
            "بالاترین احترام (하십시오체 + کلمات احترام)", "محترمانهٔ معمولی (해요체)", "دوستانه (반말)"};

    static String koreanRule(int tone) {
        if (tone == FRIENDLY) {
            return "Korean speech level: friendly casual 반말 (해체), as between close friends of the same age.";
        }
        if (tone == POLITE) {
            return "Korean speech level: polite 해요체 (-아요/-어요 endings) with subject honorific -(으)시- for the listener; "
                    + "never 반말.";
        }
        return "Korean speech level: the HIGHEST formal honorific level, 하십시오체. Statements end in -(스)ㅂ니다, "
                + "questions in -(스)ㅂ니까, requests in -(으)십시오, -아/어 주십시오 or -아/어 주시겠습니까, suggestions in "
                + "-(으)시지요. Never use 해요체, 반말 or 해라체. Use subject honorifics -(으)시- for the listener and any "
                + "respected person, honorific vocabulary (드시다/잡수시다, 계시다, 주무시다, 말씀하시다, 편찮으시다, 돌아가시다, "
                + "연세, 성함, 댁, 생신, 진지, 께서, 께), and humble forms for the speaker (저/저희 never 나/우리, 드리다, "
                + "여쭙다, 뵙다, 말씀드리다, 모시다). Address people by title + 님 (교수님, 선생님, 고객님), never 당신 or 너.";
    }

    static String persianRule(int tone) {
        if (tone == FRIENDLY) {
            return "Persian: warm colloquial everyday Persian (محاوره‌ای و خودمانی), addressing the listener as «تو».";
        }
        return "Persian: polite, respectful Persian, addressing the listener as «شما», with respectful verbs where natural "
                + "(بفرمایید، تشریف بیاورید، میل کنید، فرمودید) — natural, not stiff.";
    }

    static final class Scenario {
        final String name, context;
        final String[][] terms, phrases;     // {Persian, Korean}

        Scenario(String name, String context, String[][] terms, String[][] phrases) {
            this.name = name;
            this.context = context;
            this.terms = terms;
            this.phrases = phrases;
        }

        /** Instruction text for the translation models. */
        String prompt() {
            StringBuilder b = new StringBuilder("Situation: ").append(context).append(' ');
            if (terms.length > 0) {
                b.append("Use these exact Persian ↔ Korean terms when they occur: ");
                for (int i = 0; i < terms.length; i++) {
                    if (i > 0) b.append("; ");
                    b.append(terms[i][0]).append(" = ").append(terms[i][1]);
                }
                b.append(". ");
            }
            return b.toString();
        }
    }

    private static final String BASE = "A live spoken conversation in South Korea between a Persian-speaking foreign "
            + "researcher and a Korean person. ";

    static final Scenario[] ALL = {
            new Scenario("عمومی  일반", BASE + "Everyday conversation.",
                    new String[][]{},
                    new String[][]{
                            {"سلام، از آشنایی با شما خوشوقتم.", "안녕하십니까. 만나 뵙게 되어 반갑습니다."},
                            {"من پژوهشگر دانشگاه ملی گیونگسانگ هستم.", "저는 경상국립대학교 연구원입니다."},
                            {"من کره‌ای بلد نیستم؛ با این برنامه صحبت می‌کنم.", "제가 한국어를 하지 못해서 번역 앱으로 말씀드리겠습니다."},
                            {"لطفاً کمی آهسته‌تر صحبت کنید.", "조금만 천천히 말씀해 주시겠습니까?"},
                            {"ممکن است دوباره بفرمایید؟", "다시 한번 말씀해 주시겠습니까?"},
                            {"لطفاً اینجا بنویسید.", "여기에 적어 주시겠습니까?"},
                            {"ببخشید که زحمت دادم.", "번거롭게 해 드려서 죄송합니다."},
                            {"خیلی ممنونم.", "대단히 감사합니다."},
                    }),
            new Scenario("دانشگاه و استاد  대학교·교수님", BASE
                    + "At the university: talking with a professor, the department office or lab members about research "
                    + "in aerospace engineering and computational fluid dynamics (CFD). Address the professor as 교수님.",
                    new String[][]{
                            {"استاد", "교수님"}, {"استاد راهنما", "지도교수님"}, {"دفتر گروه", "학과사무실"},
                            {"آزمایشگاه پژوهشی", "연구실"}, {"پژوهشگر پسادکتری", "박사후연구원"}, {"مقاله", "논문"},
                            {"جلسه", "회의"}, {"پروژهٔ پژوهشی", "연구 과제"}, {"گزارش", "보고서"}, {"ارائه", "발표"},
                            {"مهلت", "마감일"}, {"مهندسی هوافضا", "항공우주공학"}, {"دینامیک سیالات محاسباتی", "전산유체역학"},
                            {"شبیه‌سازی", "시뮬레이션"}, {"شبکهٔ محاسباتی", "격자"}, {"حل‌گر", "솔버"},
                            {"جریان تراکم‌پذیر", "압축성 유동"}, {"عدد ماخ", "마하수"}, {"امضا", "서명"},
                    },
                    new String[][]{
                            {"استاد، چند دقیقه وقت دارید؟", "교수님, 잠시 시간 괜찮으십니까?"},
                            {"نتایج شبیه‌سازی را آماده کرده‌ام.", "시뮬레이션 결과를 준비했습니다."},
                            {"ممکن است نظرتان را دربارهٔ این مقاله بفرمایید؟", "이 논문에 대해 고견을 말씀해 주시겠습니까?"},
                            {"جلسه را برای چه زمانی تنظیم کنم؟", "회의 일정을 언제로 잡으면 좋으시겠습니까?"},
                            {"گزارش را تا فردا برایتان ایمیل می‌کنم.", "보고서는 내일까지 이메일로 보내 드리겠습니다."},
                            {"این فرم به امضای شما نیاز دارد.", "이 서류에 교수님의 서명이 필요합니다."},
                            {"ببخشید که دیر کردم.", "늦어서 죄송합니다."},
                            {"از راهنمایی‌تان سپاسگزارم.", "지도해 주셔서 진심으로 감사드립니다."},
                    }),
            new Scenario("بیمارستان و داروخانه  병원·약국", BASE
                    + "At a hospital, clinic or pharmacy. Translate symptoms, body parts, medicine names, doses and times "
                    + "exactly; never guess or soften medical information.",
                    new String[][]{
                            {"پذیرش", "접수"}, {"نوبت", "예약"}, {"بیمهٔ درمانی ملی", "국민건강보험"}, {"نسخه", "처방전"},
                            {"دارو", "약"}, {"تب", "열"}, {"سردرد", "두통"}, {"سرفه", "기침"}, {"درد", "통증"},
                            {"حساسیت", "알레르기"}, {"فشار خون", "혈압"}, {"آزمایش خون", "혈액 검사"}, {"اورژانس", "응급실"},
                            {"روزی سه بار بعد از غذا", "하루 세 번 식후"},
                    },
                    new String[][]{
                            {"می‌خواهم برای معاینه نوبت بگیرم.", "진료 예약을 하고 싶습니다."},
                            {"از دیروز تب و سرفه دارم.", "어제부터 열이 나고 기침을 합니다."},
                            {"اینجا درد می‌کند.", "여기가 아픕니다."},
                            {"به این دارو حساسیت دارم.", "저는 이 약에 알레르기가 있습니다."},
                            {"بیمهٔ درمانی ملی کره دارم.", "국민건강보험에 가입되어 있습니다."},
                            {"این دارو را روزی چند بار مصرف کنم؟", "이 약은 하루에 몇 번 복용해야 합니까?"},
                            {"لطفاً دستور مصرف را بنویسید.", "복용 방법을 적어 주시겠습니까?"},
                            {"وضعیت اورژانسی است، لطفاً کمک کنید.", "응급 상황입니다. 도와주십시오."},
                    }),
            new Scenario("ادارهٔ مهاجرت و ادارات  출입국·관공서", BASE
                    + "At the immigration office or a government office. Keep the names of documents and procedures exact.",
                    new String[][]{
                            {"کارت اقامت", "외국인등록증"}, {"ویزا", "비자"}, {"تمدید اقامت", "체류기간 연장"},
                            {"تغییر نوع ویزا", "체류자격 변경"}, {"گذرنامه", "여권"}, {"گواهی اشتغال", "재직증명서"},
                            {"قرارداد اجاره", "임대차계약서"}, {"عکس پرسنلی", "증명사진"}, {"هزینه", "수수료"},
                            {"فرم درخواست", "신청서"}, {"اعلام تغییر آدرس", "체류지 변경 신고"}, {"نوبت قبلی", "방문 예약"},
                    },
                    new String[][]{
                            {"برای تمدید اقامت آمده‌ام.", "체류기간 연장 신청을 하러 왔습니다."},
                            {"چه مدارکی لازم است؟", "어떤 서류가 필요합니까?"},
                            {"از قبل نوبت گرفته‌ام.", "방문 예약을 하고 왔습니다."},
                            {"آدرسم تغییر کرده و آمده‌ام اعلام کنم.", "체류지가 변경되어 신고하러 왔습니다."},
                            {"کارت اقامت کی آماده می‌شود؟", "외국인등록증은 언제 받을 수 있습니까?"},
                            {"این فرم را چطور پر کنم؟", "이 신청서는 어떻게 작성해야 합니까?"},
                            {"گواهی اشتغال دانشگاه را آورده‌ام.", "대학교에서 발급받은 재직증명서를 가져왔습니다."},
                            {"هزینه را کجا پرداخت کنم؟", "수수료는 어디에서 납부합니까?"},
                    }),
            new Scenario("بانک  은행", BASE + "At a bank. Keep amounts, account numbers and fees exact.",
                    new String[][]{
                            {"حساب بانکی", "계좌"}, {"افتتاح حساب", "계좌 개설"}, {"کارت بانکی", "체크카드"},
                            {"انتقال پول", "계좌이체"}, {"حوالهٔ خارجی", "해외송금"}, {"رمز", "비밀번호"},
                            {"بانکداری اینترنتی", "인터넷뱅킹"}, {"کارمزد", "수수료"}, {"شعبه", "지점"},
                    },
                    new String[][]{
                            {"می‌خواهم حساب باز کنم.", "계좌를 개설하고 싶습니다."},
                            {"کارت بانکی هم می‌خواهم.", "체크카드도 발급받고 싶습니다."},
                            {"می‌خواهم پول به خارج از کشور بفرستم.", "해외송금을 하고 싶습니다."},
                            {"کارمزدش چقدر است؟", "수수료는 얼마입니까?"},
                            {"رمزم را فراموش کرده‌ام.", "비밀번호를 잊어버렸습니다."},
                            {"می‌خواهم بانکداری اینترنتی را فعال کنم.", "인터넷뱅킹을 신청하고 싶습니다."},
                    }),
            new Scenario("خوابگاه و مسکن  기숙사·주거", BASE + "At the dormitory office or with a landlord.",
                    new String[][]{
                            {"خوابگاه", "기숙사"}, {"دفتر خوابگاه", "기숙사 행정실"}, {"هزینهٔ خوابگاه", "기숙사비"},
                            {"ودیعه", "보증금"}, {"اجارهٔ ماهانه", "월세"}, {"قرارداد", "계약서"}, {"تعمیر", "수리"},
                            {"گرمایش", "난방"}, {"آب گرم", "온수"}, {"تخلیهٔ اتاق", "퇴실"}, {"تفکیک زباله", "분리수거"},
                    },
                    new String[][]{
                            {"آب گرم اتاقم قطع است.", "제 방에 온수가 나오지 않습니다."},
                            {"گرمایش کار نمی‌کند.", "난방이 작동하지 않습니다."},
                            {"لطفاً کسی را برای تعمیر بفرستید.", "수리해 주실 분을 보내 주시겠습니까?"},
                            {"هزینهٔ خوابگاه را چطور پرداخت کنم؟", "기숙사비는 어떻게 납부합니까?"},
                            {"تا کی باید اتاق را تخلیه کنم؟", "퇴실은 언제까지 해야 합니까?"},
                            {"زباله‌ها را کجا تفکیک کنم؟", "분리수거는 어디에서 합니까?"},
                    }),
            new Scenario("فروشگاه و رستوران  가게·식당", BASE + "At a shop, market or restaurant.",
                    new String[][]{
                            {"صورتحساب", "계산서"}, {"نقد", "현금"}, {"گوشت خوک", "돼지고기"}, {"حلال", "할랄"},
                            {"تند", "매운"}, {"بیرون‌بر", "포장"}, {"کیسه", "봉투"}, {"تخفیف", "할인"},
                            {"مرجوع کردن", "환불"}, {"تعویض", "교환"},
                    },
                    new String[][]{
                            {"آیا در این غذا گوشت خوک یا الکل هست؟", "이 음식에 돼지고기나 술이 들어갑니까?"},
                            {"لطفاً تند نباشد.", "맵지 않게 해 주십시오."},
                            {"لطفاً بیرون‌بر بدهید.", "포장해 주십시오."},
                            {"با کارت پرداخت می‌کنم.", "카드로 계산하겠습니다."},
                            {"قیمتش چقدر است؟", "얼마입니까?"},
                            {"می‌خواهم این را مرجوع کنم.", "이것을 환불하고 싶습니다."},
                            {"لطفاً صورتحساب را بدهید.", "계산서를 주시겠습니까?"},
                    }),
            new Scenario("حمل‌ونقل  교통", BASE + "In a taxi, bus or train, at a station or an airport, or asking the way.",
                    new String[][]{
                            {"ترمینال اتوبوس", "버스 터미널"}, {"ایستگاه قطار", "기차역"}, {"ایستگاه اتوبوس", "버스 정류장"},
                            {"بلیت", "승차권"}, {"رفت و برگشت", "왕복"}, {"یک‌طرفه", "편도"}, {"سکو", "승강장"},
                            {"تأخیر", "지연"}, {"فرودگاه", "공항"}, {"رسید", "영수증"},
                    },
                    new String[][]{
                            {"لطفاً به این آدرس بروید.", "이 주소로 가 주십시오."},
                            {"لطفاً همین‌جا نگه دارید.", "여기에서 세워 주십시오."},
                            {"یک بلیت به سئول می‌خواهم.", "서울행 승차권 한 장 주십시오."},
                            {"این اتوبوس به دانشگاه می‌رود؟", "이 버스는 대학교로 갑니까?"},
                            {"چقدر طول می‌کشد؟", "얼마나 걸립니까?"},
                            {"کجا باید پیاده شوم؟", "어디에서 내려야 합니까?"},
                            {"لطفاً رسید بدهید.", "영수증을 주시겠습니까?"},
                    }),
    };
}
