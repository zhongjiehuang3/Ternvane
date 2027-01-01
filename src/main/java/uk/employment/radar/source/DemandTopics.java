package uk.employment.radar.source;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Prefer the stated subject over incidental words in procurement boilerplate. */
final class DemandTopics {
    private record Topic(String family, String label, Pattern words) {}

    private static final List<Topic> TOPICS = new ArrayList<>();

    private static void add(String family, String... pairs) {
        for (int i = 0; i < pairs.length; i += 2) {
            TOPICS.add(
                    new Topic(
                            family,
                            pairs[i],
                            Pattern.compile("(?i)\\b(?:" + pairs[i + 1] + ")\\b")));
        }
    }

    static {
        add(
                "AI & automation",
                "Virtual assistants",
                "chatbots?|virtual assistants?",
                "Document extraction",
                "ocr|document extraction|invoice capture",
                "Predictive models",
                "machine learning|predictive models?|artificial intelligence|AI",
                "Process automation",
                "workflow automation|process automation|rpa",
                "Knowledge search",
                "knowledge base|semantic search|retrieval augmented");
        add(
                "Software",
                "Web development",
                "websites?|web development|web design",
                "Mobile apps",
                "mobile apps?|mobile applications?|ios|android",
                "Business applications",
                "software engineer|backend engineer|frontend engineer|developer|digital"
                    + " interactives?|software|platform development|saas|applications developer",
                "Integration",
                "api integration|systems? integration|middleware",
                "IT support",
                "IT support|service desk|software maintenance|hosting");
        add(
                "Data",
                "Data ingestion",
                "data ingestion|data pipeline|etl|data engineer",
                "Data quality",
                "data quality|data cleansing|data migration",
                "Reporting",
                "business intelligence|dashboards?|power bi|analytics|data analyst",
                "Forecasting",
                "forecasting|forecasts?|data scientist",
                "Data platforms",
                "data warehouse|data platform|databricks|snowflake");
        add(
                "People",
                "Technical staffing",
                "technical staff|engineering recruitment",
                "Sales staffing",
                "sales recruitment|sales representative",
                "Management",
                "head of|general manager|managing director",
                "Recruitment",
                "staffing|recruitment|workforce|human resources",
                "Learning",
                "training|apprenticeships?|learning|educational|coaching");
        add(
                "Marketing",
                "Search visibility",
                "seo|search engine optimisation",
                "Advertising",
                "advertising|media buying|campaigns?",
                "Business development",
                "sales|business development|lead generation|account executive",
                "Social media",
                "social media|content creation",
                "Brand strategy",
                "brand|branding|marketing|communications");
        add(
                "Finance",
                "Accounting",
                "audit|accounting|invoic\\w+|payroll",
                "Cost control",
                "cost control|cost reduction|quantity survey\\w*",
                "Treasury",
                "treasury|cash flow|payments?",
                "Tax",
                "tax|taxation",
                "Funding",
                "finance|investments?|financial|lending|credit|loans?|savings|banking");
        add(
                "Risk & compliance",
                "Cybersecurity",
                "cyber\\w*|information security",
                "Data protection",
                "privacy|data protection|gdpr",
                "Compliance",
                "compliance|due diligence|regulatory|legal services|fraud|risk",
                "Identity",
                "identity management|access control|authentication",
                "Continuity",
                "disaster recovery|business continuity|backup");
        add(
                "Supply chain",
                "Sourcing",
                "procurement|sourcing|framework agreement",
                "Inventory",
                "warehouse|inventory|stock management",
                "Logistics",
                "transport\\w*|freight|logistics|waste|recycling|courier",
                "Equipment",
                "equipment|hardware|vehicles?|devices?|supply of",
                "Inspection",
                "inspection|quality assurance|testing");
        add(
                "Expansion",
                "New markets",
                "international expansion|market entry|overseas",
                "Localisation",
                "translation|interpreting|localisation",
                "Facilities",
                "construction|refurbishment|building works|housing|renovation|redevelopment",
                "Partnerships",
                "partnerships?|distribution channel",
                "New products",
                "product development|product manager|product design|new products?");
        add(
                "Operations",
                "Customer management",
                "crm|customer relationship",
                "Resource planning",
                "erp|enterprise resource planning",
                "Project delivery",
                "program manager|programme manager|project management|programme management|project"
                    + " manager",
                "Service delivery",
                "funeral|mediation|customer service|support"
                    + " services?|care|catering|cleaning|maintenance|repair\\w*",
                "Collaboration",
                "collaboration|intranet|sharepoint");
    }

    static String[] identify(String title, String body) {
        for (String text : List.of(title, body.substring(0, Math.min(body.length(), 550)))) {
            Topic first = null;
            int pos = Integer.MAX_VALUE;
            for (var tag : TOPICS) {
                var m = tag.words.matcher(text);
                if (m.find() && m.start() < pos) {
                    first = tag;
                    pos = m.start();
                }
            }
            if (first != null) return new String[] {first.family, first.label};
        }
        return new String[] {"Other", "Review required"};
    }
}
