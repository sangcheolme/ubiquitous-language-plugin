package io.github.ubiquitous;

import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.Term;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Checks that the terms a name needs are among those sent to the AI from a large glossary. */
public class GlossarySearchTest {

    /** Terms that can be the answer: Korean | English | description | other names mentioned in the description */
    private static final String CORE = """
            회원|Member|서비스에 가입해 강의를 듣는 사람|유저, User, Customer
            강사|Instructor|강의를 만들고 제공하는 사람|선생님, Teacher
            강의|Course|특정한 주제를 학습하도록 구성한 상품|Class, Lecture
            수업|Lesson|강의를 구성하는 학습 단위 하나|
            수강|Enrollment|회원이 강의를 신청하고 학습하는 것|Registration
            진도|Progress|강의에서 얼마나 학습했는지 나타내는 비율|
            수료|Completion|강의를 끝까지 들어 기준을 채운 상태|Finish
            수료증|Certificate|강의를 끝낸 회원에게 발급하는 증명서|
            쿠폰|Coupon|결제 금액을 할인해 주는 증서|Voucher
            할인|Discount|정가에서 깎아 주는 금액|
            결제|Payment|주문한 금액을 지불하는 것|Pay
            환불|Refund|지불한 돈을 돌려주는 것|Payback
            정산|Settlement|판매 수익을 강사에게 나누어 지급하는 것|Payout
            장바구니|Cart|구매할 강의를 담아 두는 곳|Basket
            주문|Order|회원이 강의를 구매하겠다고 요청한 것|Purchase
            위시리스트|Wishlist|나중에 살 강의를 모아 둔 목록|찜, Favorite
            수강평|Review|강의를 들은 회원이 남기는 평가|후기, 리뷰
            평점|Rating|강의에 매긴 별점의 평균|Score
            질문|Question|수업을 듣다가 모르는 것을 묻는 글|문의
            답변|Answer|질문에 대한 해결 글|Reply
            공지|Announcement|강사가 수강생에게 알리는 글|Notice
            휴면|Dormancy|1년 넘게 로그인하지 않은 회원의 상태|Inactive
            탈퇴|Withdrawal|회원이 서비스 이용을 그만두는 것|Leave
            등급|Grade|구매 실적에 따라 회원을 나눈 단계|Level
            적립금|Reward|구매하면 쌓이고 다음 구매에 쓰는 돈|포인트, Point
            구독|Subscription|매달 요금을 내고 강의를 무제한으로 듣는 상품|멤버십
            로드맵|Roadmap|순서대로 들을 강의를 묶은 학습 경로|커리큘럼
            초안|Draft|아직 공개하지 않은 강의|
            게시|Publication|작성한 강의를 외부에 공개하는 것|Open
            심사|Inspection|공개 전에 강의 품질을 확인하는 절차|검수, Check
            반려|Rejection|품질 기준에 맞지 않아 되돌려 보내는 것|거절
            제재|Sanction|규칙을 어긴 회원의 이용을 제한하는 것|차단, Ban, Block
            신고|Report|부적절한 글을 운영자에게 알리는 것|
            과제|Assignment|수업을 듣고 제출하는 실습|숙제, Homework
            채점|Grading|제출한 과제에 점수를 매기는 것|
            출석|Attendance|그날 수업을 들었음을 기록한 것|
            협력사|Party|함께 강의를 제작하는 외부 회사|거래처, Vendor
            계약|Contract|강사와 수익 배분을 약속한 것|Agreement
            수수료|Commission|판매 금액에서 플랫폼이 가져가는 몫|Fee
            세금계산서|TaxInvoice|부가세를 신고하려고 발행하는 문서|Bill
            """;

    /** Kind | answer | current name | comment and code. The kind says where the clue to the answer is. */
    private static final String CASES = """
            용어가 주석에 있음|쿠폰|process|// 강의 결제 금액에 할인 쿠폰을 적용한다\\nint process(int price, long id)
            용어가 주석에 있음|수강|doIt|// 회원의 수강을 취소한다\\nvoid doIt(long id)
            용어가 주석에 있음|환불|handle|// 7일 안에 요청하면 전액 환불한다\\nvoid handle(Long orderId)
            용어가 주석에 있음|정산|run|/** 매달 말일에 강사별로 정산한다. */\\nvoid run(YearMonth month)
            용어가 주석에 있음|휴면|update|// 1년 동안 접속하지 않으면 휴면으로 바꾼다\\nvoid update(LocalDate today)
            용어가 주석에 있음|진도|calc|// 완료한 수업 수로 진도를 계산한다\\ndouble calc(int done, int total)
            용어가 주석에 있음|수료증|make|// 수료증을 PDF로 만든다\\nbyte[] make(long id)
            용어가 주석에 있음|등급|check|// 구매 금액에 따라 등급을 올린다\\nvoid check(int amount)
            용어가 주석에 있음|반려|no|// 심사에서 탈락하면 사유와 함께 반려한다\\nvoid no(String reason)
            용어가 주석에 있음|수수료|get|// 판매 금액에서 수수료를 뺀다\\nint get(int amount)
            용어가 코드에 있음|강의|find|List<Course> find(String keyword) { return courseRepository.search(keyword); }
            용어가 코드에 있음|장바구니|add|void add(long id) { cart.items().add(id); }
            용어가 코드에 있음|수강평|save|void save(Review review) { reviews.add(review); }
            용어가 코드에 있음|결제|execute|void execute(PaymentRequest request) { gateway.send(request); }
            용어가 코드에 있음|과제|submit|void submit(File file) { assignments.save(new Assignment(file)); }
            용어가 코드에 있음|구독|renew|void renew() { subscription.extend(Period.ofMonths(1)); }
            용어가 코드에 있음|공지|send|void send(String text) { announcementSender.send(text); }
            용어가 코드에 있음|출석|mark|void mark(LocalDate date) { attendances.add(date); }
            다른 이름만 있음|회원|findUser|User findUser(String email) { return repository.get(email); }
            다른 이름만 있음|적립금|add|// 구매하면 포인트를 쌓아 준다\\nvoid add(int amount)
            다른 이름만 있음|수강평|write|// 후기를 작성한다\\nvoid write(String text)
            다른 이름만 있음|제재|act|// 욕설을 쓴 사람을 차단한다\\nvoid act(long id)
            다른 이름만 있음|위시리스트|toggle|// 하트를 누르면 찜 상태를 바꾼다\\nvoid toggle(long id)
            다른 이름만 있음|협력사|getVendor|String getVendor(long id) { return names.get(id); }
            다른 이름만 있음|심사|verify|// 등록한 영상을 검수한다\\nvoid verify(long id)
            다른 이름만 있음|과제|upload|// 숙제를 올린다\\nvoid upload(File file)
            다른 이름만 있음|정산|calc|int calcPayout(int sales) { return sales * 7 / 10; }
            다른 이름만 있음|로드맵|make|// 커리큘럼을 새로 짠다\\nvoid make(String title)
            설명에만 있음|수강|doIt|// 회원이 강의를 신청한다\\nvoid doIt(long id)
            설명에만 있음|평점|avg|// 별점의 평균을 구한다\\ndouble avg(List<Integer> values)
            설명에만 있음|환불|back|// 지불한 돈을 돌려준다\\nvoid back(long id)
            설명에만 있음|수료증|print|// 끝낸 사람에게 증명서를 발급한다\\nvoid print(long id)
            설명에만 있음|초안|list|// 아직 공개하지 않은 것만 보여 준다\\nList<Long> list()
            설명에만 있음|채점|set|// 제출한 답안에 점수를 매긴다\\nvoid set(int value)
            설명에만 있음|구독|join|// 매달 요금을 내는 상품에 가입한다\\nvoid join(long id)
            설명에만 있음|세금계산서|issue|// 부가세 신고용 문서를 발행한다\\nvoid issue(long id)
            겹치는 글자 없음|탈퇴|remove|// 계정을 없앤다\\nvoid remove(long id)
            겹치는 글자 없음|장바구니|put|// 살 물건을 잠시 보관한다\\nvoid put(long id)
            겹치는 글자 없음|출석|stamp|// 오늘 접속했다고 표시한다\\nvoid stamp()
            겹치는 글자 없음|협력사|register|// 공동 제작 업체를 등록한다\\nvoid register(String name)
            """;

    private static final String MODIFIERS = """
            상품 Product,배송 Delivery,재고 Stock,창고 Warehouse,직원 Employee,부서 Department,급여 Payroll,휴가 Vacation,\
            근무 Work,채용 Recruitment,예산 Budget,전표 Voucher,거래 Transaction,계좌 Account,카드 Card,은행 Bank,\
            송금 Remittance,대출 Loan,이자 Interest,보험 Insurance,청구 Claim,병원 Hospital,환자 Patient,진료 Treatment,\
            예약 Reservation,객실 Room,여행 Travel,항공 Flight,좌석 Seat,공연 Performance,티켓 Ticket,광고 Advertisement,\
            캠페인 Campaign,메시지 Message,알림 Notification,메일 Mail,문서 Document,결재 Approval,회의 Meeting,일정 Schedule,\
            프로젝트 Project,업무 Task,설비 Facility,자재 Material,생산 Production,품질 Quality,불량 Defect,검사 Test,\
            차량 Vehicle,운전자 Driver,노선 Route,정류장 Stop,화물 Freight,매장 Store,점포 Branch,행사 Event""";
    private static final String SUFFIXES = """
            이력 History,상태 Status,금액 Amount,번호 Number,일자 Date,기간 Period,사유 Reason,유형 Type,구분 Category,\
            코드 Code,이름 Name,설명 Description,담당자 Manager,신청 Request,신청자 Requester,승인 Approval,승인자 Approver,\
            취소 Cancellation,취소 사유 CancelReason,변경 Change,변경 이력 ChangeHistory,등록 Entry,등록일 EntryDate,\
            만료일 ExpiryDate,시작일 StartDate,종료일 EndDate,목록 List,상세 Detail,요약 Summary,통계 Statistics,\
            합계 Total,평균 Average,비율 Ratio,한도 Limit,잔액 Balance,수량 Quantity,단가 UnitPrice,총액 GrossAmount,\
            기준 Criteria,기준일 BaseDate,정책 Policy,규칙 Rule,조건 Condition,대상 Target,대상자 TargetPerson,그룹 Group,\
            분류 Classification,단계 Stage,순서 Sequence,우선순위 Priority,권한 Permission,접근 Access,잠금 Lock,\
            요청 Inquiry,요청일 InquiryDate,응답 Response,결과 Result,결과 코드 ResultCode,오류 Error,오류 내용 ErrorDetail,\
            첨부 Attachment,파일 File,이미지 Image,링크 Link,주소 Address,연락처 Contact,이메일 Email,전화번호 Phone,\
            국가 Country,지역 Region,언어 Language,통화 Currency,세금 Tax,세율 TaxRate,할인율 DiscountRate,\
            가격 Price,원가 Cost,수익 Profit,매출 Sales,비용 Expense,예상 Forecast,실적 Result,목표 Goal,\
            달성률 AchievementRate,점수 Point,순위 Rank,버전 Version,템플릿 Template,양식 Form,항목 Item,속성 Attribute,\
            설정 Setting,옵션 Option,메모 Memo,비고 Remark,태그 Tag,키워드 Keyword,출처 Source,경로 Path,위치 Location,방식 Method""";

    static List<Term> core() {
        return CORE.lines().map(line -> line.split("\\|", -1))
                .map(cells -> new Term(cells[0], cells[1],
                        cells[2] + (cells[3].isEmpty() ? "" : ". " + cells[3] + "라고 쓰지 않는다"), 0)).toList();
    }

    /** Fills up to the size with compounds containing the answer terms and with other business terms. */
    public static List<Term> large(int size) {
        List<Term> core = core();
        List<Term> result = new ArrayList<>(core);
        List<String[]> bases = new ArrayList<>(core.stream().map(term -> new String[]{term.word(), term.code()}).toList());
        for (String base : MODIFIERS.split(",")) bases.add(base.split(" "));
        Set<String> seen = new HashSet<>();
        String[] suffixes = SUFFIXES.split(",");
        for (int depth = 0; result.size() < size; depth++) {
            for (int s = 0; s < suffixes.length && result.size() < size; s++) {
                int cut = suffixes[s].lastIndexOf(' ');
                String korean = suffixes[s].substring(0, cut), english = suffixes[s].substring(cut + 1);
                for (String[] base : bases) {
                    if (result.size() == size) break;
                    String more = depth == 0 ? "" : " " + depth + "차";
                    String name = base[0] + " " + korean + more;
                    if (!seen.add(name)) continue;
                    result.add(new Term(name, base[1] + english + (depth == 0 ? "" : depth),
                            base[0] + "의 " + korean + " 정보를 나타내는 항목", 0));
                }
            }
        }
        java.util.Collections.shuffle(result, new java.util.Random(7));
        return result;
    }

    private static NamingRequest request(String[] cells) {
        String code = cells[3].replace("\\n", "\n");
        // Unrelated code around the target is sent too
        String around = """
                package com.example.app;
                import java.util.List;
                public class AppService {
                    private final OrderRepository orders;
                    // 직원의 근무 일정을 조회한다
                    List<Schedule> schedules(long employeeId) { return scheduleRepository.findAll(employeeId); }
                    // 상품 재고를 줄인다
                    void decrease(Product product, int quantity) { product.stock().minus(quantity); }
                """ + code + """

                    // 배송 상태를 바꾼다
                    void ship(Delivery delivery) { delivery.start(); }
                }""";
        return new NamingRequest("method", cells[2], "", "JAVA", "AppService.java", around, code);
    }

    @Test
    public void findsNeededTermsAmongTenThousand() throws Exception {
        StringBuilder report = new StringBuilder();
        for (int size : new int[]{1000, 10_000, 50_000}) {
            List<Term> terms = large(size);
            long start = System.nanoTime();
            Glossary glossary = new Glossary(terms);
            glossary.relevant(request(CASES.lines().findFirst().orElseThrow().split("\\|", -1)), 100);
            long build = (System.nanoTime() - start) / 1_000_000;
            Map<String, int[]> found = new TreeMap<>();
            List<String> missed = new ArrayList<>();
            long searching = 0;
            int chars = 0;
            for (String line : CASES.lines().toList()) {
                String[] cells = line.split("\\|", -1);
                start = System.nanoTime();
                List<Term> picked = glossary.relevant(request(cells), 100);
                searching += System.nanoTime() - start;
                assertEquals(100, picked.size());
                chars = Math.max(chars, picked.stream().mapToInt(t -> t.toString().length()).sum());
                int rank = picked.stream().map(Term::word).toList().indexOf(cells[1]);
                int[] count = found.computeIfAbsent(cells[0], key -> new int[3]);
                count[0]++;
                if (rank >= 0) count[1]++;
                if (rank >= 0 && rank < 20) count[2]++;
                if (rank < 0) missed.add(cells[1] + "/" + cells[2]);
            }
            report.append(size).append("개: 첫 준비 ").append(build).append("ms, 검색 평균 ")
                    .append(searching / 40_000).append("us\n");
            found.forEach((kind, count) -> report.append("  ").append(kind).append(": 상위 100 ").append(count[1])
                    .append('/').append(count[0]).append(", 상위 20 ").append(count[2]).append('\n'));
            report.append("  놓침: ").append(missed).append('\n');
            if (size <= 10_000) {
                found.forEach((kind, count) -> {
                    if (!kind.startsWith("겹치는")) assertTrue(kind + missed, count[1] >= count[0] - 1);
                });
            }
        }
        Files.writeString(Path.of(System.getProperty("java.io.tmpdir"), "glossary-search.txt"), report);
    }

    @Test
    public void sendsASmallGlossaryWhole() {
        List<Term> terms = large(200);
        assertEquals(terms, new Glossary(terms).relevant(request("x|x|doIt|void doIt()".split("\\|"))));
        assertEquals(100, new Glossary(large(201)).relevant(request("x|x|doIt|void doIt()".split("\\|"))).size());
    }

    @Test
    public void alwaysSendsAgreedVerbsFromALargeGlossary() {
        Term find = Term.of("동사", "조회", "find", ""), verb = Term.of(" Verb ", "change", "", "");
        List<Term> terms = new java.util.ArrayList<>(large(300));
        terms.addAll(List.of(find, verb));
        Glossary glossary = new Glossary(terms);
        List<Term> sent = glossary.relevant(request("x|x|doIt|void doIt()".split("\\|")));
        assertEquals(102, sent.size());
        assertEquals(List.of(find, verb), sent.subList(100, 102));
        assertEquals("- change = change [ Verb ]", verb.toLine());
        assertTrue(!Term.of("행위", "수강 신청", "Enrollment", "").isVerb());
        // The tool lists verbs separately so that they do not mix with business terms
        assertTrue(glossary.search(request("x|조회|find|void find()".split("\\|")), 30).stream().noneMatch(Term::isVerb));
    }
}
